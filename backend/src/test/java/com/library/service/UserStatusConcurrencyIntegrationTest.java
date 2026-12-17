package com.library.service;

import com.library.common.constant.ReservationStatusConstant;
import com.library.common.exception.BusinessException;
import com.library.dto.UserDTO;
import com.library.entity.Reservation;
import com.library.mapper.SysUserMapper;
import com.library.service.impl.UserServiceImpl;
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
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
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
 * 用户状态并发与最后管理员保护回归（真实 MySQL 测试库 library_db_junit）：
 * 1) 最后一名可用管理员不能被冻结/删除/降级；
 * 2) 冻结读者会取消其有效预约（READ COMMITTED + 行锁）；
 * 3) 冻结在管理员集合锁上阻塞期间并发提交的预约，释放锁后必须被取消（验证先锁管理员集合 + 目标用户行 + RC）；
 * 4) 两名管理员并发互冻只允许一个成功，可用管理员数不会归零；
 * 5) update/delete/toggleStatus 的隔离级别与 lockAdminsForUpdate SQL 的元数据守卫。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("UserService 状态并发与最后管理员保护（真实 MySQL 测试库 + Spring 事务）")
class UserStatusConcurrencyIntegrationTest {

    private static final long ADMIN_ID = 1L;
    private static final long READER_ZHANGSAN = 3L;
    private static final long BOOK_2 = 2L;

    @Autowired
    private UserService userService;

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

    private Integer activeAdminCount() {
        return intOf("SELECT COUNT(*) FROM sys_user WHERE role='ADMIN' AND status=1 AND deleted=0");
    }

    private Connection rawConn() throws Exception {
        String url = "jdbc:mysql://" + TestDb.HOST + ":" + TestDb.PORT + "/" + TestDb.NAME
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true";
        Connection c = DriverManager.getConnection(url, TestDb.USER, TestDb.PWD);
        c.setAutoCommit(false);
        return c;
    }

    /** 是否有事务正在等待 sys_user 表的行锁（确认冻结线程确实阻塞在锁上，而非尚未开始）。 */
    private boolean waitingOnSysUserLock() {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM performance_schema.data_lock_waits w "
                        + "JOIN performance_schema.data_locks l ON w.BLOCKING_ENGINE_LOCK_ID = l.ENGINE_LOCK_ID "
                        + "WHERE l.OBJECT_NAME = 'sys_user'", Integer.class);
        return n != null && n > 0;
    }

    @Test
    @DisplayName("最后管理员不能冻结：toggleStatus(1) 抛 BusinessException（含「系统至少需要一名」）且 admin 状态仍为 1")
    void toggleStatus_rejectsFreezingLastActiveAdmin() {
        BusinessException e = assertThrows(BusinessException.class, () -> userService.toggleStatus(ADMIN_ID));
        assertTrue(e.getMessage() != null && e.getMessage().contains("系统至少需要一名"),
                "异常信息应包含「系统至少需要一名」，实际：" + e.getMessage());
        assertEquals(1, intOf("SELECT status FROM sys_user WHERE id = ?", ADMIN_ID).intValue(),
                "冻结被拒后管理员状态应保持 1");
    }

    @Test
    @DisplayName("最后管理员不能删除/降级：delete(1) 与 update(admin→READER) 均被最后可用管理员护栏拒绝")
    void deleteAndUpdate_rejectRemovingLastActiveAdmin() {
        BusinessException de = assertThrows(BusinessException.class, () -> userService.delete(ADMIN_ID));
        assertTrue(de.getMessage() != null && de.getMessage().contains("系统至少需要一名"),
                "删除异常信息应包含「系统至少需要一名」，实际：" + de.getMessage());
        assertEquals(0, intOf("SELECT deleted FROM sys_user WHERE id = ?", ADMIN_ID).intValue(),
                "删除被拒后管理员不应被逻辑删除");

        UserDTO dto = new UserDTO();
        dto.setId(ADMIN_ID);
        dto.setRealName("系统管理员");
        dto.setRole("READER");
        BusinessException ue = assertThrows(BusinessException.class, () -> userService.update(dto));
        assertTrue(ue.getMessage() != null && ue.getMessage().contains("系统至少需要一名"),
                "降级异常信息应包含「系统至少需要一名」，实际：" + ue.getMessage());
        assertEquals("ADMIN", jdbc.queryForObject("SELECT role FROM sys_user WHERE id = ?", String.class, ADMIN_ID),
                "降级被拒后管理员角色应保持 ADMIN");
    }

    @Test
    @DisplayName("冻结读者会取消有效预约：reserve(3,2) 得 READY 后 toggleStatus(3) 使预约变为 CANCELLED，再次切换恢复启用")
    void toggleStatus_freezeReaderCancelsActiveReservation() {
        Reservation r = reservationService.reserve(READER_ZHANGSAN, BOOK_2);
        assertNotNull(r.getId());
        assertEquals(ReservationStatusConstant.READY, r.getStatus(), "book2 有库存，预约应为待取（READY）");

        userService.toggleStatus(READER_ZHANGSAN);

        assertEquals(0, intOf("SELECT status FROM sys_user WHERE id = ?", READER_ZHANGSAN).intValue(),
                "冻结后用户状态应为 0");
        assertEquals(ReservationStatusConstant.CANCELLED,
                intOf("SELECT status FROM reservation WHERE id = ?", r.getId()).intValue(),
                "冻结读者后其有效预约应被取消（status=4）");

        userService.toggleStatus(READER_ZHANGSAN);
        assertEquals(1, intOf("SELECT status FROM sys_user WHERE id = ?", READER_ZHANGSAN).intValue(),
                "再次切换应恢复启用（status=1）");
    }

    @Test
    @DisplayName("冻结旧快照漏取消并发预约：冻结阻塞在管理员集合锁上，期间提交预约，释放锁后预约必须被取消")
    void toggleStatus_blocksOnAdminLock_andCancelsConcurrentReservation() throws Exception {
        Connection holder = rawConn();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<Void> future = null;
        try {
            // 原始连接持有管理员集合行锁（与 lockAdminsForUpdate 相同 SQL），模拟管理员集合被其它事务占用
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT id FROM sys_user WHERE role='ADMIN' AND deleted=0 ORDER BY id FOR UPDATE")) {
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "原始连接应能锁到管理员行");
                    assertEquals(ADMIN_ID, rs.getLong(1), "种子应有一名管理员 id=1");
                }
            }

            final java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
            future = pool.submit(() -> {
                started.countDown();
                userService.toggleStatus(READER_ZHANGSAN);
                return null;
            });
            assertTrue(started.await(5, TimeUnit.SECONDS), "冻结线程应已启动");

            // 等待冻结事务真正阻塞在管理员集合行锁上（最多 2 秒；不无限等待）
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (System.nanoTime() < deadline && !waitingOnSysUserLock()) {
                Thread.sleep(20);
            }
            assertFalse(future.isDone(), "冻结应在管理员集合行锁上阻塞（新实现首条语句即 lockAdminsForUpdate）");
            assertTrue(waitingOnSysUserLock(), "应观测到冻结事务正在等待 sys_user 行锁");

            // 冻结阻塞期间：读者 3 预约 book2（reserve 不碰管理员行，应成功）
            Reservation reservation = reservationService.reserve(READER_ZHANGSAN, BOOK_2);
            assertNotNull(reservation.getId(), "冻结阻塞期间预约应成功");
            assertTrue(ReservationStatusConstant.READY.equals(reservation.getStatus())
                            || ReservationStatusConstant.WAITING.equals(reservation.getStatus()),
                    "应存在 READY/WAITING 有效预约，实际状态：" + reservation.getStatus());
            Integer active = intOf("SELECT COUNT(*) FROM reservation WHERE user_id = 3 AND status IN (1, 2)");
            assertTrue(active != null && active > 0, "库内应有读者 3 的有效预约");

            // 释放原始连接锁 → 冻结继续：READ COMMITTED 下看到刚提交的预约并取消
            holder.rollback();
            holder.close();
            holder = null;

            final Future<Void> freezeFuture = future;
            freezeFuture.get(10, TimeUnit.SECONDS);

            assertEquals(0, intOf("SELECT status FROM sys_user WHERE id = ?", READER_ZHANGSAN).intValue(),
                    "释放锁后冻结应成功（status=0）");
            assertEquals(ReservationStatusConstant.CANCELLED,
                    intOf("SELECT status FROM reservation WHERE id = ?", reservation.getId()).intValue(),
                    "并发提交的有效预约应被取消（status=4），不能被旧快照漏掉");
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
    @DisplayName("两名管理员并发互冻只允许一个成功：恰好 1 成功 + 1 被护栏拒绝，最终可用管理员数为 1")
    void concurrentFreezeOfTwoAdmins_allowsExactlyOneSuccess() throws Exception {
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status) "
                + "SELECT 'admin2', password, '管理员二', 'ADMIN', 1 FROM sys_user WHERE id = 1");
        Long admin2Id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'admin2'", Long.class);
        assertNotNull(admin2Id, "应插入第二名管理员 admin2");
        assertEquals(2, activeAdminCount().intValue(), "插入后应有 2 名可用管理员");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            Callable<Throwable> freezeAdmin1 = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                try {
                    userService.toggleStatus(ADMIN_ID);
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            };
            Callable<Throwable> freezeAdmin2 = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                try {
                    userService.toggleStatus(admin2Id);
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            };
            Future<Throwable> f1 = pool.submit(freezeAdmin1);
            Future<Throwable> f2 = pool.submit(freezeAdmin2);
            Throwable r1 = f1.get(20, TimeUnit.SECONDS);
            Throwable r2 = f2.get(20, TimeUnit.SECONDS);

            int success = 0;
            int guardRejected = 0;
            for (Throwable t : new Throwable[]{r1, r2}) {
                if (t == null) {
                    success++;
                } else {
                    assertTrue(t instanceof BusinessException, "并发冻结失败应为 BusinessException，实际：" + t);
                    assertTrue(t.getMessage() != null && t.getMessage().contains("系统至少需要一名"),
                            "护栏异常信息应包含「系统至少需要一名」，实际：" + t.getMessage());
                    guardRejected++;
                }
            }
            assertEquals(1, success, "两名管理员并发互冻应恰好 1 个成功");
            assertEquals(1, guardRejected, "另一个应被最后可用管理员护栏拒绝");
            assertEquals(1, activeAdminCount().intValue(), "并发互冻后可用管理员数必须仍为 1（不能归零）");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("元数据守卫：update/delete/toggleStatus 均为 READ COMMITTED，lockAdminsForUpdate 按 id 升序 FOR UPDATE")
    void userWriteFlowsUseReadCommittedAndAdminLockSql() throws Exception {
        assertReadCommitted(UserServiceImpl.class, "update", UserDTO.class);
        assertReadCommitted(UserServiceImpl.class, "delete", Long.class);
        assertReadCommitted(UserServiceImpl.class, "toggleStatus", Long.class);

        Select sel = SysUserMapper.class.getMethod("lockAdminsForUpdate").getAnnotation(Select.class);
        assertNotNull(sel, "SysUserMapper.lockAdminsForUpdate 应有 @Select 注解");
        String sql = String.join(" ", sel.value()).toUpperCase();
        assertTrue(sql.contains("FOR UPDATE"), "lockAdminsForUpdate 应使用 FOR UPDATE：" + sql);
        assertTrue(sql.contains("ORDER BY ID"), "lockAdminsForUpdate 应按 id 升序加锁：" + sql);
        assertTrue(sql.contains("ADMIN"), "lockAdminsForUpdate 应限定管理员角色：" + sql);
    }

    private static void assertReadCommitted(Class<?> type, String method, Class<?>... params) throws Exception {
        Transactional tx = type.getMethod(method, params).getAnnotation(Transactional.class);
        assertNotNull(tx, type.getSimpleName() + "." + method + " 应有 @Transactional");
        assertEquals(Isolation.READ_COMMITTED, tx.isolation(),
                type.getSimpleName() + "." + method + " 应为 READ COMMITTED");
    }
}
