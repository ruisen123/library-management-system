package com.library.service;

import com.library.common.constant.ReservationStatusConstant;
import com.library.dto.BookDTO;
import com.library.entity.Reservation;
import com.library.mapper.ReservationMapper;
import com.library.service.impl.BookServiceImpl;
import com.library.service.impl.BorrowServiceImpl;
import com.library.service.impl.ReservationServiceImpl;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 预约并发回归（2026-12-17 死锁修复）：真实 MySQL 测试库 library_db_junit。
 *
 * 背景：B07-A 写负载（借→续借→还 + 预约→取消）在 8 并发 / 9057 请求里暴露 1 次 InnoDB 死锁：
 *   事务 A（书 19796 的 reserve）执行 SELECT IFNULL(MAX(queue_no),0) ... WHERE book_id=19796 FOR UPDATE，
 *   目标书尚无预约记录时走 uk_reservation_book_queue 范围扫描，锁住了"上一本书"19793 的最后一条索引记录
 *   并等待其主键行；事务 B（书 19793 的 cancel）已改主键行、又在 promoteNext 的当前读里等待该索引记录
 *   → AB-BA 死锁（code=503 系统繁忙）。
 * 修复：① selectMaxQueueNo 改为不加锁的普通读（图书行锁已串行化同书并发，READ COMMITTED 语句级新快照可见最新提交）；
 *       ② 预约/借还写事务统一 READ COMMITTED，使 selectActiveByBookForUpdate 只锁本书记录、不加间隙锁。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("Reservation 并发回归（跨书锁隔离 / READ COMMITTED / 并发序号）")
class ReservationConcurrencyIntegrationTest {

    private static final long READER_ZHANGSAN = 3L; // 张三：在借 2 册、无逾期、无欠费

    @Autowired
    private ReservationService reservationService;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetDb() {
        TestDb.reset();
    }

    // —— 工具：读取 Mapper 注解里的真实 SQL（保证测试跟着实现走，而不是另抄一份 SQL）——
    private static String mapperSql(String method) throws Exception {
        Select sel = ReservationMapper.class.getMethod(method, Long.class).getAnnotation(Select.class);
        assertNotNull(sel, method + " 应有 @Select 注解");
        return String.join(" ", sel.value());
    }

    private static Connection rawConn(String isolation) throws Exception {
        String url = "jdbc:mysql://" + TestDb.HOST + ":" + TestDb.PORT + "/" + TestDb.NAME
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true";
        Connection c = DriverManager.getConnection(url, TestDb.USER, TestDb.PWD);
        try (Statement st = c.createStatement()) {
            st.execute("SET SESSION innodb_lock_wait_timeout=2");
            if (isolation != null) {
                st.execute("SET SESSION transaction_isolation='" + isolation + "'");
            }
        }
        c.setAutoCommit(false);
        return c;
    }

    private long threadId(Connection c) throws Exception {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT THREAD_ID FROM performance_schema.threads WHERE PROCESSLIST_ID = CONNECTION_ID()")) {
            assertTrue(rs.next(), "应能取到当前连接的 performance_schema THREAD_ID");
            return rs.getLong(1);
        }
    }

    private List<Map<String, Object>> recordLocks(long threadId) {
        return jdbc.queryForList("SELECT INDEX_NAME, LOCK_MODE, LOCK_DATA FROM performance_schema.data_locks "
                + "WHERE OBJECT_NAME='reservation' AND LOCK_TYPE='RECORD' AND THREAD_ID=?", threadId);
    }

    @Test
    @DisplayName("队列号分配为普通读：相邻书持有预约行锁时不阻塞、且本查询不持有任何预约表锁")
    void maxQueueNoReadDoesNotLockOrBlockOnAdjacentBook() throws Exception {
        // book3 有效预约（READY q1 + WAITING q2）；book4 尚无任何预约记录（相邻的"下一本书"）
        jdbc.update("INSERT INTO reservation (book_id,user_id,status,queue_no,ready_time,expire_time) VALUES "
                + "(3,3,2,1,NOW(),DATE_ADD(NOW(),INTERVAL 7 DAY)),(3,5,1,2,NULL,NULL)");

        String maxSql = mapperSql("selectMaxQueueNo").replace("#{bookId}", "?");
        assertFalse(maxSql.toUpperCase().contains("FOR UPDATE"),
                "selectMaxQueueNo 不得再使用 FOR UPDATE（会锁到上一本书的索引记录）：" + maxSql);

        try (Connection holder = rawConn(null); Connection maxReader = rawConn("READ-COMMITTED")) {
            // 模拟 promoteNext：持有 book3 有效预约的当前读锁（FOR UPDATE）
            String activeSql = mapperSql("selectActiveByBookForUpdate").replace("#{bookId}", "?");
            try (PreparedStatement ps = holder.prepareStatement(activeSql)) {
                ps.setLong(1, 3L);
                try (ResultSet rs = ps.executeQuery()) {
                    int rows = 0;
                    while (rs.next()) {
                        rows++;
                    }
                    assertEquals(2, rows, "book3 应有 2 条有效预约被当前读锁住");
                }
            }

            // 修复前：FOR UPDATE 的 MAX(book4) 会等待 holder 持有的 (book3,2) 索引记录 → 2s 超时/死锁。
            try (PreparedStatement ps = maxReader.prepareStatement(maxSql)) {
                ps.setLong(1, 4L);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(0, rs.getInt(1), "book4 还没有预约记录，最大队列号应为 0");
                }
            }
            assertEquals(0, recordLocks(threadId(maxReader)).size(),
                    "普通读不得在 reservation 表上持有任何记录锁：" + recordLocks(threadId(maxReader)));
            maxReader.rollback();
            holder.rollback();
        }
    }

    @Test
    @DisplayName("READ COMMITTED 下有效预约当前读只锁本书记录（无间隙锁），不阻塞相邻书插入预约")
    void activeScanUnderReadCommittedLocksOnlyOwnRecords() throws Exception {
        jdbc.update("INSERT INTO reservation (book_id,user_id,status,queue_no,ready_time,expire_time) VALUES "
                + "(3,3,2,1,NOW(),DATE_ADD(NOW(),INTERVAL 7 DAY)),(3,5,1,2,NULL,NULL)");
        String activeSql = mapperSql("selectActiveByBookForUpdate").replace("#{bookId}", "?");

        try (Connection holder = rawConn("READ-COMMITTED");
             Connection inserter = rawConn("READ-COMMITTED")) {
            long holderTid;
            try (PreparedStatement ps = holder.prepareStatement(activeSql)) {
                ps.setLong(1, 3L);
                try (ResultSet rs = ps.executeQuery()) {
                    int rows = 0;
                    while (rs.next()) {
                        rows++;
                    }
                    assertEquals(2, rows);
                }
            }
            holderTid = threadId(holder);
            List<Map<String, Object>> locks = recordLocks(holderTid);
            assertFalse(locks.isEmpty(), "当前读应至少持有本书 2 条预约记录锁");
            Set<String> ownPrimaryIds = new HashSet<>(jdbc.queryForList(
                    "SELECT CAST(id AS CHAR) FROM reservation WHERE book_id=3", String.class));
            for (Map<String, Object> lock : locks) {
                String index = String.valueOf(lock.get("INDEX_NAME"));
                String mode = String.valueOf(lock.get("LOCK_MODE"));
                String data = String.valueOf(lock.get("LOCK_DATA"));
                assertTrue(mode.toUpperCase().contains("REC_NOT_GAP"),
                        "READ COMMITTED 下只应有非间隙记录锁（REC_NOT_GAP），不应出现间隙锁/next-key 锁：" + lock);
                assertFalse(data.startsWith("supremum"), "不应锁到 supremum 伪记录：" + lock);
                if ("PRIMARY".equals(index)) {
                    assertTrue(ownPrimaryIds.contains(data.split(",")[0]), "只应锁本书预约的主键行：" + lock);
                } else {
                    assertEquals("uk_reservation_book_queue", index, "只应持有 uk 索引记录锁：" + lock);
                    assertTrue(data.startsWith("3,"), "不应锁到相邻书的索引记录：" + lock);
                }
            }

            // 相邻书 book4 插入预约：若存在(3,last)之后的间隙锁会被拦住（2s 超时）
            try (PreparedStatement ps = inserter.prepareStatement(
                    "INSERT INTO reservation (book_id,user_id,status,queue_no,ready_time,expire_time) "
                            + "VALUES (4,4,2,1,NOW(),DATE_ADD(NOW(),INTERVAL 7 DAY))")) {
                assertEquals(1, ps.executeUpdate(), "相邻书插入应成功、不被阻塞");
            }
            inserter.commit();
            holder.rollback();
        }
    }

    @Test
    @DisplayName("写事务隔离级别守卫：预约/借/还/图书编辑相关写方法均为 READ COMMITTED")
    void writeFlowsUseReadCommittedIsolation() throws Exception {
        assertReadCommitted(ReservationServiceImpl.class, "reserve", Long.class, Long.class);
        assertReadCommitted(ReservationServiceImpl.class, "cancel", Long.class);
        assertReadCommitted(ReservationServiceImpl.class, "fulfillOnBorrow", Long.class, Long.class);
        assertReadCommitted(ReservationServiceImpl.class, "promoteAfterReturn", Long.class);
        assertReadCommitted(ReservationServiceImpl.class, "cancelActiveByUser", Long.class);
        assertReadCommitted(ReservationServiceImpl.class, "expireOverdue");
        assertReadCommitted(BorrowServiceImpl.class, "borrow", Long.class, Long.class);
        assertReadCommitted(BorrowServiceImpl.class, "returnBook", Long.class);
        assertReadCommitted(BookServiceImpl.class, "update", Long.class, BookDTO.class);
    }

    private static void assertReadCommitted(Class<?> type, String method, Class<?>... params) throws Exception {
        Transactional tx = type.getMethod(method, params).getAnnotation(Transactional.class);
        assertNotNull(tx, type.getSimpleName() + "." + method + " 应有 @Transactional");
        assertEquals(Isolation.READ_COMMITTED, tx.isolation(), type.getSimpleName() + "." + method + " 应为 READ COMMITTED");
    }

    @Test
    @DisplayName("并发回归：取消 READY 预约（触发顺延当前读）与相邻书新预约并发，无死锁/无异常")
    void concurrentCancelReadyAndReserveAdjacentBookNoDeadlock() throws Exception {
        int iterations = 15;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 1; i <= iterations; i++) {
                Reservation ready = reservationService.reserve(READER_ZHANGSAN, 2L); // book2 有库存 → READY
                assertEquals(ReservationStatusConstant.READY, ready.getStatus());
                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<Reservation> cancelling = pool.submit(() -> {
                    barrier.await();
                    return reservationService.cancel(ready.getId()); // wasReady → promoteNext(book2) 当前读
                });
                Future<Reservation> reserving = pool.submit(() -> {
                    barrier.await();
                    return reservationService.reserve(READER_ZHANGSAN, 3L); // 相邻书 book3 新预约（分配队列号）
                });
                Reservation cancelled = cancelling.get(15, TimeUnit.SECONDS);
                Reservation waiting = reserving.get(15, TimeUnit.SECONDS);
                assertEquals(ReservationStatusConstant.CANCELLED, cancelled.getStatus());
                assertNotNull(waiting.getId());
                assertEquals(ReservationStatusConstant.WAITING, waiting.getStatus());
                assertEquals(i, waiting.getQueueNo().intValue(), "book3 队列号应逐次递增且不重复");
                reservationService.cancel(waiting.getId()); // 清理等待中的预约，进入下一轮
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("同书并发预约（READ COMMITTED + 普通读 MAX）：队列号唯一且连续，不撞唯一键")
    void concurrentReservesOnSameBookAllocateUniqueQueueNumbers() throws Exception {
        // 让 5 号（缴清欠费）、6 号（把逾期在借改为未到期）与 3 号一起具备预约资格
        jdbc.update("UPDATE fine_record SET status = 2 WHERE user_id = 5");
        jdbc.update("UPDATE borrow_record SET due_date = '2027-01-15' WHERE id = 5");
        Long[] readers = {3L, 5L, 6L};
        ExecutorService pool = Executors.newFixedThreadPool(readers.length);
        try {
            for (int round = 1; round <= 3; round++) {
                CyclicBarrier barrier = new CyclicBarrier(readers.length);
                List<Future<Reservation>> futures = new ArrayList<>();
                for (Long userId : readers) {
                    futures.add(pool.submit(() -> {
                        barrier.await();
                        return reservationService.reserve(userId, 3L); // book3 库存 0 → 全部进入排队
                    }));
                }
                Set<Integer> queueNos = new TreeSet<>();
                for (Future<Reservation> f : futures) {
                    Reservation r = f.get(15, TimeUnit.SECONDS);
                    assertNotNull(r.getId());
                    assertEquals(ReservationStatusConstant.WAITING, r.getStatus());
                    queueNos.add(r.getQueueNo());
                }
                assertEquals(Set.of(1, 2, 3), queueNos, "第 " + round + " 轮 3 个并发预约的队列号应为 1/2/3 且互不重复");
                assertEquals(3, jdbc.queryForObject(
                        "SELECT COUNT(*) FROM reservation WHERE book_id=3", Integer.class).intValue());
                jdbc.update("DELETE FROM reservation WHERE book_id=3"); // 清理本轮，下一轮重新从 1 开始
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
