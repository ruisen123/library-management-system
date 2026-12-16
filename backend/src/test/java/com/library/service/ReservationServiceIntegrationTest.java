package com.library.service;

import com.library.common.constant.ReservationStatusConstant;
import com.library.common.exception.BusinessException;
import com.library.entity.Reservation;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 预约核心不变量集成测试：真实 MySQL 测试库（library_db_junit，绝不触碰 library_db）
 * + 完整 Spring 事务栈；队列「有副本直接待取 / 无副本排队 / 还书后队首顺延」。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("ReservationService 核心不变量（真实 MySQL 测试库 + Spring 事务）")
class ReservationServiceIntegrationTest {

    private static final long READER_ZHANGSAN = 3L;  // 正常读者：在借 2 册，无逾期、无欠费
    private static final long READER_FROZEN_LISI = 4L;
    private static final long READER_WANGWU = 5L;    // 有 2.50 元未缴罚金（测前需缴清才合格）

    @Autowired
    private ReservationService reservationService;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetDb() {
        TestDb.reset();
    }

    private Integer intOf(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private void expectBusinessFailure(String messagePart, Executable action) {
        BusinessException e = assertThrows(BusinessException.class, action);
        assertTrue(e.getMessage() != null && e.getMessage().contains(messagePart),
                "异常信息应包含「" + messagePart + "」，实际：" + e.getMessage());
    }

    @Test
    @DisplayName("有可借副本且无人排队：预约直接进入待取书（READY），并写入 7 天取书截止")
    void reserve_withAvailableStock_becomesReady() {
        Reservation r = reservationService.reserve(READER_ZHANGSAN, 2L); // book2 库存 3

        assertNotNull(r.getId());
        assertEquals(ReservationStatusConstant.READY, r.getStatus());
        assertEquals(1, r.getQueueNo());
        assertNotNull(r.getReadyTime());
        assertNotNull(r.getExpireTime());
        assertEquals(7, ChronoUnit.DAYS.between(r.getReadyTime().toLocalDate(), r.getExpireTime().toLocalDate()));
        assertEquals(1, intOf("SELECT COUNT(*) FROM operation_log WHERE operation = 'RESERVE'"));
    }

    @Test
    @DisplayName("无库存：预约进入排队（WAITING），不写得到书时间")
    void reserve_withoutStock_waitsInQueue() {
        Reservation r = reservationService.reserve(READER_ZHANGSAN, 3L); // book3 库存 0

        assertEquals(ReservationStatusConstant.WAITING, r.getStatus());
        assertEquals(1, r.getQueueNo());
        assertNull(r.getReadyTime());
        assertNull(r.getExpireTime());
    }

    @Test
    @DisplayName("第二位预约者排到队尾：queue_no 按申请顺序递增")
    void reserve_secondReader_joinsQueueTail() {
        jdbc.update("UPDATE fine_record SET status = 2 WHERE user_id = 5"); // 王五缴清欠费，恢复资格

        Reservation first = reservationService.reserve(READER_ZHANGSAN, 3L);
        Reservation second = reservationService.reserve(READER_WANGWU, 3L);

        assertEquals(1, first.getQueueNo());
        assertEquals(2, second.getQueueNo());
        assertEquals(ReservationStatusConstant.WAITING, second.getStatus());
    }

    @Test
    @DisplayName("副本释放后顺延：队首由排队中提升为待取书，并即时落库到书通知")
    void promoteAfterReturn_movesQueueHeadToReady() {
        Reservation first = reservationService.reserve(READER_ZHANGSAN, 3L);
        assertEquals(ReservationStatusConstant.WAITING, first.getStatus());

        jdbc.update("UPDATE book SET stock = stock + 1 WHERE id = 3"); // 模拟还书回补的副本
        reservationService.promoteAfterReturn(3L);

        assertEquals(ReservationStatusConstant.READY, intOf("SELECT status FROM reservation WHERE id = ?", first.getId()));
        Timestamp ready = jdbc.queryForObject("SELECT ready_time FROM reservation WHERE id = ?", Timestamp.class, first.getId());
        Timestamp expire = jdbc.queryForObject("SELECT expire_time FROM reservation WHERE id = ?", Timestamp.class, first.getId());
        assertNotNull(ready);
        assertNotNull(expire);
        assertEquals(7, ChronoUnit.DAYS.between(ready.toLocalDateTime().toLocalDate(), expire.toLocalDateTime().toLocalDate()));
        assertEquals(1, intOf("SELECT COUNT(*) FROM notification WHERE dedup_key = ?", "READY:" + first.getId()));
    }

    @Test
    @DisplayName("冻结读者：拒绝预约，不落任何预约行")
    void reserve_failsWhenReaderFrozen() {
        expectBusinessFailure("账号已冻结", () -> reservationService.reserve(READER_FROZEN_LISI, 2L));

        assertEquals(0, intOf("SELECT COUNT(*) FROM reservation"));
    }

    @Test
    @DisplayName("正在借阅同书的读者：不能再预约该书")
    void reserve_failsWhenAlreadyBorrowingSameBook() {
        // 张三在借《深入理解计算机系统》(book1)
        expectBusinessFailure("正在借阅", () -> reservationService.reserve(READER_ZHANGSAN, 1L));

        assertEquals(0, intOf("SELECT COUNT(*) FROM reservation"));
    }
}
