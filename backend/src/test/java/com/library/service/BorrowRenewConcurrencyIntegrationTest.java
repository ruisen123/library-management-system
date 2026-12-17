package com.library.service;

import com.library.common.constant.ReservationStatusConstant;
import com.library.common.exception.BusinessException;
import com.library.entity.BorrowRecord;
import com.library.entity.Reservation;
import com.library.mapper.BorrowRecordMapper;
import com.library.service.impl.BorrowServiceImpl;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.UserContext;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.AfterEach;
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
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 续借并发与冻结读者回归（真实 MySQL 测试库 library_db_junit）：
 * 1) 冻结读者禁止续借；
 * 2) 图书已有有效预约时禁止续借；
 * 3) 续借在 borrow_record 行锁上阻塞期间并发提交预约，释放锁后续借必须看到新预约并拒绝
 *    （验证续借先锁流水行 + READ COMMITTED，而不是先普通读建立旧快照）；
 * 4) renew 事务隔离级别与 Mapper 加锁 SQL 的元数据守卫。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("BorrowService 续借并发与冻结读者回归（真实 MySQL 测试库 + Spring 事务）")
class BorrowRenewConcurrencyIntegrationTest {

    private static final long READER_ZHANGSAN = 3L;   // 正常读者：可借书、无欠费
    private static final long READER_WANGWU = 5L;     // 有未缴罚金，缴清后可用于预约
    private static final long BOOK_2 = 2L;            // 种子库存 3

    @Autowired
    private BorrowService borrowService;

    @Autowired
    private ReservationService reservationService;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetDb() {
        TestDb.reset();
        UserContext.clear();
    }

    @AfterEach
    void clearUserContext() {
        UserContext.clear();
    }

    private Integer intOf(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private LocalDate dueDateOf(long recordId) {
        Date d = jdbc.queryForObject("SELECT due_date FROM borrow_record WHERE id = ?", Date.class, recordId);
        assertNotNull(d, "due_date 不应为空");
        return d.toLocalDate();
    }

    private void payReader5Fine() {
        jdbc.update("UPDATE fine_record SET status = 2 WHERE user_id = 5");
    }

    private Connection rawConn() throws Exception {
        String url = "jdbc:mysql://" + TestDb.HOST + ":" + TestDb.PORT + "/" + TestDb.NAME
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true";
        Connection c = DriverManager.getConnection(url, TestDb.USER, TestDb.PWD);
        c.setAutoCommit(false);
        return c;
    }

    /** 是否有事务正在等待 borrow_record 表的行锁（用于确认续借线程确实阻塞在锁上，而非尚未开始）。 */
    private boolean renewWaitingOnBorrowRecord() {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM performance_schema.data_lock_waits w "
                        + "JOIN performance_schema.data_locks l ON w.BLOCKING_ENGINE_LOCK_ID = l.ENGINE_LOCK_ID "
                        + "WHERE l.OBJECT_NAME = 'borrow_record'", Integer.class);
        return n != null && n > 0;
    }

    @Test
    @DisplayName("冻结读者被拒：借书后冻结账号，续借抛 BusinessException（含「冻结」）且续借次数/应还日期不变")
    void renew_rejectsFrozenReader() {
        BorrowRecord rec = borrowService.borrow(READER_ZHANGSAN, BOOK_2);
        long recordId = rec.getId();
        LocalDate dueBefore = dueDateOf(recordId);

        jdbc.update("UPDATE sys_user SET status = 0 WHERE id = 3");

        BusinessException e = assertThrows(BusinessException.class, () -> borrowService.renew(recordId));
        assertTrue(e.getMessage() != null && e.getMessage().contains("冻结"),
                "异常信息应包含「冻结」，实际：" + e.getMessage());
        assertEquals(0, intOf("SELECT renew_count FROM borrow_record WHERE id = ?", recordId));
        assertEquals(dueBefore, dueDateOf(recordId), "续借失败后 due_date 不应变化");
    }

    @Test
    @DisplayName("已有有效预约被拒：图书被预约（READY）后续借抛 BusinessException（含「已有读者预约」）且 renew_count 仍 0")
    void renew_rejectsWhenBookHasActiveReservation() {
        BorrowRecord rec = borrowService.borrow(READER_ZHANGSAN, BOOK_2);
        long recordId = rec.getId();
        LocalDate dueBefore = dueDateOf(recordId);

        payReader5Fine();
        Reservation reservation = reservationService.reserve(READER_WANGWU, BOOK_2);
        assertNotNull(reservation.getId(), "预约应成功并生成预约记录");
        assertEquals(ReservationStatusConstant.READY, reservation.getStatus(), "book2 有库存，预约应为待取（READY）");

        BusinessException e = assertThrows(BusinessException.class, () -> borrowService.renew(recordId));
        assertTrue(e.getMessage() != null && e.getMessage().contains("已有读者预约"),
                "异常信息应包含「已有读者预约」，实际：" + e.getMessage());
        assertEquals(0, intOf("SELECT renew_count FROM borrow_record WHERE id = ?", recordId));
        assertEquals(dueBefore, dueDateOf(recordId), "续借失败后 due_date 不应变化");
    }

    @Test
    @DisplayName("续借快照后并发预约：续借阻塞在 borrow_record 行锁上，期间提交预约，释放锁后续借必须看到新预约并拒绝")
    void renew_blocksOnRecordRowLock_andSeesConcurrentReservation() throws Exception {
        BorrowRecord rec = borrowService.borrow(READER_ZHANGSAN, BOOK_2);
        final long recordId = rec.getId();
        final LocalDate dueBefore = dueDateOf(recordId);

        Connection holder = rawConn();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<BorrowRecord> future = null;
        try {
            // 原始连接持有 borrow_record 行锁，模拟续借开始前已被其它事务占用的流水行
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT id FROM borrow_record WHERE id = ? FOR UPDATE")) {
                ps.setLong(1, recordId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "原始连接应能锁到借阅记录行");
                }
            }

            final CountDownLatch started = new CountDownLatch(1);
            future = pool.submit(() -> {
                started.countDown();
                return borrowService.renew(recordId);
            });
            assertTrue(started.await(5, TimeUnit.SECONDS), "续借线程应已启动");

            // 等待续借事务真正阻塞在 borrow_record 行锁上（最多 2 秒；不无限等待）
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (System.nanoTime() < deadline && !renewWaitingOnBorrowRecord()) {
                Thread.sleep(20);
            }
            assertFalse(future.isDone(), "续借应在 borrow_record 行锁上阻塞（新实现首条语句即 FOR UPDATE 当前读）");
            assertTrue(renewWaitingOnBorrowRecord(), "应观测到续借事务正在等待 borrow_record 行锁");

            // 续借阻塞期间：缴清读者 5 欠费并预约 book2（reserve 不锁 borrow_record 行，应成功）
            payReader5Fine();
            Reservation reservation = reservationService.reserve(READER_WANGWU, BOOK_2);
            assertNotNull(reservation.getId(), "续借阻塞期间预约应成功");
            assertTrue(ReservationStatusConstant.READY.equals(reservation.getStatus())
                            || ReservationStatusConstant.WAITING.equals(reservation.getStatus()),
                    "应存在 READY/WAITING 有效预约，实际状态：" + reservation.getStatus());
            Integer active = intOf("SELECT COUNT(*) FROM reservation WHERE book_id = 2 AND status IN (1, 2)");
            assertTrue(active != null && active > 0, "库内应有 book2 的有效预约");

            // 释放原始连接行锁 → 续借继续：READ COMMITTED 下读到刚提交的预约并拒绝续借
            holder.rollback();
            holder.close();
            holder = null;

            final Future<BorrowRecord> renewFuture = future;
            ExecutionException ex = assertThrows(ExecutionException.class,
                    () -> renewFuture.get(10, TimeUnit.SECONDS), "续借应因并发预约抛业务异常");
            assertTrue(ex.getCause() instanceof BusinessException,
                    "cause 应为 BusinessException，实际：" + ex.getCause());
            assertTrue(ex.getCause().getMessage() != null && ex.getCause().getMessage().contains("已有读者预约"),
                    "异常信息应包含「已有读者预约」，实际：" + ex.getCause().getMessage());
            assertEquals(0, intOf("SELECT renew_count FROM borrow_record WHERE id = ?", recordId),
                    "续借被拒后 renew_count 应仍为 0");
            assertEquals(dueBefore, dueDateOf(recordId), "续借被拒后 due_date 不应变化");
        } finally {
            if (holder != null) {
                try {
                    holder.rollback();
                } catch (Exception ignored) {
                }
                try {
                    holder.close();
                } catch (Exception ignored) {
                }
            }
            if (future != null && !future.isDone()) {
                future.cancel(true);
            }
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("元数据守卫：renew 为 READ COMMITTED 且 Mapper 的 selectByIdForUpdate 使用 FOR UPDATE 按主键锁行")
    void renew_usesReadCommittedAndRecordRowLockSql() throws Exception {
        Transactional tx = BorrowServiceImpl.class.getMethod("renew", Long.class).getAnnotation(Transactional.class);
        assertNotNull(tx, "BorrowServiceImpl.renew 应有 @Transactional");
        assertEquals(Isolation.READ_COMMITTED, tx.isolation(), "renew 必须为 READ COMMITTED");

        Select sel = BorrowRecordMapper.class.getMethod("selectByIdForUpdate", Long.class).getAnnotation(Select.class);
        assertNotNull(sel, "BorrowRecordMapper.selectByIdForUpdate 应有 @Select 注解");
        String sql = String.join(" ", sel.value()).toUpperCase();
        assertTrue(sql.contains("BORROW_RECORD"), "selectByIdForUpdate 应查 borrow_record：" + sql);
        assertTrue(sql.contains("FOR UPDATE"), "selectByIdForUpdate 应使用 FOR UPDATE 当前读：" + sql);
        assertTrue(sql.contains("ID"), "selectByIdForUpdate 应按主键查询：" + sql);
    }
}
