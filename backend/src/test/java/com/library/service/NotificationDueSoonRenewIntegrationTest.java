package com.library.service;

import com.library.common.constant.NotificationConstant;
import com.library.entity.BorrowRecord;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 到期提醒去重键回归（真实 MySQL 测试库）：
 * 续借后新应还日期再次进入到期提醒窗口时应重新生成 DUE_SOON 通知，
 * 旧通知保留不被覆盖；到期日不变时重复扫描仍按同一去重键幂等跳过。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("Notification 到期提醒续借后重新提醒（真实 MySQL 测试库）")
class NotificationDueSoonRenewIntegrationTest {

    private static final long READER_ZHANGSAN = 3L;
    private static final long BOOK_ALGORITHM_INTRO = 2L;

    @Autowired
    private BorrowService borrowService;

    @Autowired
    private NotificationService notificationService;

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

    private List<String> dueSoonDedupKeys(long userId, long borrowId) {
        return jdbc.queryForList(
                "SELECT dedup_key FROM notification WHERE user_id = ? AND biz_id = ? AND dedup_key LIKE ? ORDER BY id",
                String.class, userId, borrowId, "DUE_SOON:" + borrowId + ":%");
    }

    private void assertDueSoonNotification(String dedupKey) {
        assertEquals(NotificationConstant.TYPE_DUE_SOON,
                jdbc.queryForObject("SELECT type FROM notification WHERE dedup_key = ?", Integer.class, dedupKey),
                "通知类型应为临近到期（TYPE_DUE_SOON）");
    }

    @Test
    @DisplayName("续借后新到期日再次进入提醒窗口：新增第二条到期提醒，旧通知保留，同键重复扫描不增条目")
    void renew_newDueDateInReminderWindow_createsSecondDueSoonNotification() {
        LocalDate today = LocalDate.now();
        BorrowRecord rec = borrowService.borrow(READER_ZHANGSAN, BOOK_ALGORITHM_INTRO);
        assertNotNull(rec.getId(), "借书应生成借阅记录");

        LocalDate firstDue = today.plusDays(2);
        jdbc.update("UPDATE borrow_record SET due_date = ? WHERE id = ?",
                Date.valueOf(firstDue), rec.getId());

        notificationService.scan();
        String firstKey = "DUE_SOON:" + rec.getId() + ":" + firstDue;
        assertEquals(List.of(firstKey), dueSoonDedupKeys(READER_ZHANGSAN, rec.getId()),
                "首次扫描应只生成一条去重键含应还日期的到期提醒");
        assertDueSoonNotification(firstKey);

        BorrowRecord renewed = borrowService.renew(rec.getId());
        LocalDate renewedDue = today.plusDays(32);
        assertEquals(renewedDue, renewed.getDueDate(), "续借应在原应还日期基础上加 30 天");
        assertEquals(1, renewed.getRenewCount().intValue(), "续借次数应置为 1");
        assertEquals(renewedDue, jdbc.queryForObject(
                "SELECT due_date FROM borrow_record WHERE id = ?", Date.class, rec.getId()).toLocalDate(),
                "库内应还日期应为原到期日 +30 天");

        LocalDate secondDue = today.plusDays(1);
        jdbc.update("UPDATE borrow_record SET due_date = ? WHERE id = ?",
                Date.valueOf(secondDue), rec.getId());

        notificationService.scan();
        String secondKey = "DUE_SOON:" + rec.getId() + ":" + secondDue;
        assertEquals(List.of(firstKey, secondKey), dueSoonDedupKeys(READER_ZHANGSAN, rec.getId()),
                "新应还日期进入提醒窗口应新增一条到期提醒，且旧通知保留");
        assertDueSoonNotification(secondKey);

        notificationService.scan();
        assertEquals(List.of(firstKey, secondKey), dueSoonDedupKeys(READER_ZHANGSAN, rec.getId()),
                "应还日期未变时重复扫描不应产生第三条到期提醒");
    }
}
