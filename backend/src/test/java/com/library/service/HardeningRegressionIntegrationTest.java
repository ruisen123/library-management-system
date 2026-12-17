package com.library.service;

import com.library.common.constant.NotificationConstant;
import com.library.common.constant.ReservationStatusConstant;
import com.library.entity.Reservation;
import com.library.service.impl.NotificationEmailServiceImpl;
import com.library.service.impl.NotificationServiceImpl;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.UserContext;
import com.library.vo.EmailDispatchVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 加固回归（真实 MySQL 测试库 library_db_junit）：
 * 1) NotificationServiceImpl.create 为 REQUIRES_NEW 且 rollbackFor 包含 Exception，功能正常（去重幂等）；
 * 2) expireOverdue 重构后仍正确：过期 READY → EXPIRED 并顺延同书 WAITING → READY（单书）；
 * 3) expireOverdue 多书场景：按 bookId 升序逐书回收并分别顺延，返回计数正确；
 * 4) cancelActiveByUser 多书预约：全部取消并释放 READY 后顺延同书 WAITING；
 * 5) 邮件派发互斥字段存在，默认关闭时 dispatch() 返回全 0。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("加固回归：通知事务边界 / 预约过期与取消 / 邮件派发互斥")
class HardeningRegressionIntegrationTest {

    private static final long READER_ZHANGSAN = 3L;
    private static final long READER_WANGWU = 5L;

    @Autowired
    private ReservationService reservationService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private NotificationEmailService emailService;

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

    private void payReader5Fine() {
        jdbc.update("UPDATE fine_record SET status = 2 WHERE user_id = 5");
    }

    @Test
    @DisplayName("NotificationServiceImpl.create 为 REQUIRES_NEW + rollbackFor=Exception，且插入/去重行为正常")
    void notificationCreate_usesRequiresNew_andWorks() throws Exception {
        Method m = NotificationServiceImpl.class.getMethod("create",
                Long.class, Integer.class, String.class, String.class, String.class, Long.class, String.class);
        Transactional tx = m.getAnnotation(Transactional.class);
        assertNotNull(tx, "NotificationServiceImpl.create 应有 @Transactional");
        assertEquals(Propagation.REQUIRES_NEW, tx.propagation(),
                "create 必须为 REQUIRES_NEW（AFTER_COMMIT 监听器需独立新事务落库）");
        boolean hasException = false;
        for (Class<? extends Throwable> c : tx.rollbackFor()) {
            if (c == Exception.class) {
                hasException = true;
                break;
            }
        }
        assertTrue(hasException, "create 的 rollbackFor 应包含 Exception.class");

        String dedup = "HARDENING:CREATE:1";
        boolean ok = notificationService.create(READER_ZHANGSAN, NotificationConstant.TYPE_RESERVATION_READY,
                "测试标题", "测试内容", "HARDENING_TEST", 1L, dedup);
        assertTrue(ok, "首次 create 应返回 true");
        assertEquals(1, intOf("SELECT COUNT(*) FROM notification WHERE dedup_key = ?", dedup).intValue(),
                "应落库 1 条通知");
        assertFalse(notificationService.create(READER_ZHANGSAN, NotificationConstant.TYPE_RESERVATION_READY,
                        "测试标题", "测试内容", "HARDENING_TEST", 1L, dedup),
                "重复 dedup_key 应返回 false");
        assertEquals(1, intOf("SELECT COUNT(*) FROM notification WHERE dedup_key = ?", dedup).intValue(),
                "重复 create 不应增加通知");
    }

    @Test
    @DisplayName("过期回收（单书）：过期 READY 置 EXPIRED，同书下一位 WAITING 顺延为 READY，返回 1")
    void expireOverdue_expiresReadyAndPromotesNext() {
        // book3 种子 stock=0：两位读者预约都进入 WAITING（a 在前、b 在后）
        Reservation a = reservationService.reserve(READER_ZHANGSAN, 3L);
        assertEquals(ReservationStatusConstant.WAITING, a.getStatus(), "book3 无库存，首位预约应为 WAITING");
        payReader5Fine();
        Reservation b = reservationService.reserve(READER_WANGWU, 3L);
        assertEquals(ReservationStatusConstant.WAITING, b.getStatus(), "第二位预约应为 WAITING");
        assertEquals(2, b.getQueueNo().intValue(), "b 应排在第 2 位");

        // 增加 1 个可借副本；把队首 a 置为已过期的 READY
        jdbc.update("UPDATE book SET stock = stock + 1 WHERE id = 3");
        jdbc.update("UPDATE reservation SET status = 2, ready_time = ?, expire_time = ? WHERE id = ?",
                LocalDateTime.now().minusDays(2), LocalDateTime.now().minusDays(1), a.getId());

        int expired = reservationService.expireOverdue();
        assertEquals(1, expired, "应回收 1 条过期 READY 预约");
        assertEquals(ReservationStatusConstant.EXPIRED,
                intOf("SELECT status FROM reservation WHERE id = ?", a.getId()).intValue(),
                "a 应变为 EXPIRED(5)");
        assertEquals(ReservationStatusConstant.READY,
                intOf("SELECT status FROM reservation WHERE id = ?", b.getId()).intValue(),
                "b 应被顺延为 READY(2)");
    }

    @Test
    @DisplayName("过期回收（多书）：按 bookId 升序逐书回收并分别顺延，返回总回收数 2")
    void expireOverdue_multiBookProcessesEachBook() {
        payReader5Fine();
        // book2 / book3 均临时置 stock=0，让两位读者在每本书上都排成 WAITING（前位 a，后位 b）
        jdbc.update("UPDATE book SET stock = 0 WHERE id = 2");
        Reservation a2 = reservationService.reserve(READER_ZHANGSAN, 2L);
        Reservation b2 = reservationService.reserve(READER_WANGWU, 2L);
        Reservation a3 = reservationService.reserve(READER_ZHANGSAN, 3L);
        Reservation b3 = reservationService.reserve(READER_WANGWU, 3L);
        assertEquals(ReservationStatusConstant.WAITING, a2.getStatus());
        assertEquals(ReservationStatusConstant.WAITING, b2.getStatus());
        assertEquals(ReservationStatusConstant.WAITING, a3.getStatus());
        assertEquals(ReservationStatusConstant.WAITING, b3.getStatus());

        // 两本书各恢复 1 个可借副本；把各书队首置为已过期的 READY
        jdbc.update("UPDATE book SET stock = 1 WHERE id = 2");
        jdbc.update("UPDATE book SET stock = stock + 1 WHERE id = 3");
        LocalDateTime pastReady = LocalDateTime.now().minusDays(2);
        LocalDateTime pastExpire = LocalDateTime.now().minusDays(1);
        jdbc.update("UPDATE reservation SET status = 2, ready_time = ?, expire_time = ? WHERE id = ?",
                pastReady, pastExpire, a2.getId());
        jdbc.update("UPDATE reservation SET status = 2, ready_time = ?, expire_time = ? WHERE id = ?",
                pastReady, pastExpire, a3.getId());

        int expired = reservationService.expireOverdue();
        assertEquals(2, expired, "两本书各应回收 1 条过期 READY，总计 2");
        assertEquals(ReservationStatusConstant.EXPIRED,
                intOf("SELECT status FROM reservation WHERE id = ?", a2.getId()).intValue());
        assertEquals(ReservationStatusConstant.READY,
                intOf("SELECT status FROM reservation WHERE id = ?", b2.getId()).intValue(),
                "book2 的 b2 应被顺延为 READY");
        assertEquals(ReservationStatusConstant.EXPIRED,
                intOf("SELECT status FROM reservation WHERE id = ?", a3.getId()).intValue());
        assertEquals(ReservationStatusConstant.READY,
                intOf("SELECT status FROM reservation WHERE id = ?", b3.getId()).intValue(),
                "book3 的 b3 应被顺延为 READY");
    }

    @Test
    @DisplayName("cancelActiveByUser 多书预约：读者 3 在 book2(READY)+book3(WAITING) 的预约全部取消并顺延 book2 下一位")
    void cancelActiveByUser_cancelsMultipleBooksAndPromotes() {
        payReader5Fine();
        // book2 只留 1 个副本：reader3 先约得 READY，reader5 再约得 WAITING
        jdbc.update("UPDATE book SET stock = 1 WHERE id = 2");
        Reservation r3Book2 = reservationService.reserve(READER_ZHANGSAN, 2L);
        Reservation r5Book2 = reservationService.reserve(READER_WANGWU, 2L);
        // book3 无库存：reader3 再持一个 WAITING 预约
        Reservation r3Book3 = reservationService.reserve(READER_ZHANGSAN, 3L);
        assertEquals(ReservationStatusConstant.READY, r3Book2.getStatus());
        assertEquals(ReservationStatusConstant.WAITING, r5Book2.getStatus());
        assertEquals(ReservationStatusConstant.WAITING, r3Book3.getStatus());

        int cancelled = reservationService.cancelActiveByUser(READER_ZHANGSAN);
        assertEquals(2, cancelled, "reader3 跨两本书的 2 个有效预约应全部取消");
        assertEquals(ReservationStatusConstant.CANCELLED,
                intOf("SELECT status FROM reservation WHERE id = ?", r3Book2.getId()).intValue());
        assertEquals(ReservationStatusConstant.CANCELLED,
                intOf("SELECT status FROM reservation WHERE id = ?", r3Book3.getId()).intValue());
        assertEquals(ReservationStatusConstant.READY,
                intOf("SELECT status FROM reservation WHERE id = ?", r5Book2.getId()).intValue(),
                "取消 READY 预约释放名额后，同书下一位 WAITING 应顺延为 READY");
    }

    @Test
    @DisplayName("邮件派发：NotificationEmailServiceImpl 含 AtomicBoolean dispatching 互斥字段，默认关闭时 dispatch() 返回全 0")
    void emailDispatch_hasMutexField_andDisabledReturnsEmpty() throws Exception {
        Field f = NotificationEmailServiceImpl.class.getDeclaredField("dispatching");
        assertEquals(AtomicBoolean.class, f.getType(), "dispatch() 应有 AtomicBoolean dispatching 互斥字段");
        EmailDispatchVO vo = emailService.dispatch();
        assertNotNull(vo, "dispatch() 不应返回 null");
        assertEquals(0, vo.getSent());
        assertEquals(0, vo.getFailed());
        assertEquals(0, vo.getSkipped());
    }
}
