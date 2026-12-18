package com.library.stats;

import com.library.common.LoginUser;
import com.library.entity.BorrowRecord;
import com.library.service.BorrowService;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.sql.Date;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 跨天测试：通过测试作用域的 Clock Bean 注入可变时钟（生产默认 Clock.systemDefaultZone()，
 * 容器中无其它 Clock Bean，不与既有 Bean 冲突）。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("BorrowStatsTracker 跨天（注入可变 Clock）与对账（真实 MySQL 测试库）")
class BorrowStatsCrossDayIntegrationTest {

    static final class MutableClock extends Clock {
        private final ZoneId zone = ZoneId.systemDefault();
        private final AtomicReference<Instant> instant = new AtomicReference<>(Instant.now());

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant.get(), zone);
        }

        @Override
        public Instant instant() {
            return instant.get();
        }

        void resetToNow() {
            instant.set(Instant.now());
        }

        void setDate(LocalDate date) {
            instant.set(date.atTime(12, 0).atZone(zone).toInstant());
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    @Autowired
    private BorrowService borrowService;

    @Autowired
    private BorrowStatsTracker tracker;

    @Autowired
    private MutableClock clock;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetDbAndClock() {
        clock.resetToNow();
        TestDb.reset();
        UserContext.set(new LoginUser(2L, "librarian01", "王采编", "LIBRARIAN"));
        tracker.reconcile();
        tracker.reconcileIdleNow();
    }

    private static boolean booleanField(BorrowStatsTracker target, String name) throws Exception {
        Field f = BorrowStatsTracker.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.getBoolean(target);
    }

    private static long longField(BorrowStatsTracker target, String name) throws Exception {
        Field f = BorrowStatsTracker.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.getLong(target);
    }

    @AfterEach
    void clearUserContext() {
        UserContext.clear();
    }

    private long sqlCount(String sql, Object... args) {
        Long v = jdbc.queryForObject(sql, Long.class, args);
        return v == null ? 0L : v;
    }

    private void assertMatchesDb(LocalDate day) {
        assertEquals(day, tracker.today());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record"), tracker.totalRecords(), "totalRecords");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 1"), tracker.onBorrow(), "onBorrow");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 2"), tracker.statusCount(2), "statusCount(2)");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 3"), tracker.statusCount(3), "statusCount(3)");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE borrow_date = ?", day),
                tracker.todayBorrow(), "todayBorrow");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 2 AND return_date = ?", day),
                tracker.todayReturn(), "todayReturn");
        Map<String, Long> expectedMonths = new HashMap<>();
        jdbc.query("SELECT borrow_month, COUNT(*) AS cnt FROM borrow_record GROUP BY borrow_month",
                rs -> {
                    expectedMonths.put(rs.getString(1), rs.getLong(2));
                });
        assertEquals(expectedMonths, tracker.monthlyBorrowCounts(), "monthlyBorrowCounts");
    }

    @Test
    @DisplayName("跨天：Clock 前进一天后读触发重建，todayBorrow/todayReturn 按新一天归零且 total/status 不变")
    void dayRollover_refreshesTodayCountersFromDb() {
        LocalDate day1 = LocalDate.now();
        borrowService.borrow(3L, 5L); // 第 1 天借 1 笔
        borrowService.returnBook(2L); // 第 1 天还 1 笔（种子记录 2：张三在借、未逾期）
        assertEquals(1, tracker.todayBorrow());
        assertEquals(1, tracker.todayReturn());
        assertEquals(9, tracker.totalRecords());
        assertEquals(4, tracker.onBorrow()); // 种子 4 + 借 1 - 还 1
        assertMatchesDb(day1);

        // Clock 前进到次日：读 todayBorrow 触发跨天重建（按新一天从 DB 重算）
        LocalDate day2 = day1.plusDays(1);
        clock.setDate(day2);
        assertEquals(day2, tracker.today());
        assertEquals(0, tracker.todayBorrow());
        assertEquals(0, tracker.todayReturn());
        assertEquals(9, tracker.totalRecords());
        assertEquals(4, tracker.onBorrow());
        assertMatchesDb(day2);

        // 外部写入一条 day2 的记录（借出并当日归还）→ 对账（MAX(id) 不一致）后计入 day2 今日数
        jdbc.update("INSERT INTO borrow_record (user_id, book_id, borrow_date, due_date, return_date, status, renew_count) "
                        + "VALUES (3, 1, ?, ?, ?, 2, 0)",
                Date.valueOf(day2), Date.valueOf(day2.plusDays(30)), Date.valueOf(day2));
        tracker.reconcile();
        assertEquals(1, tracker.todayBorrow());
        assertEquals(1, tracker.todayReturn());
        assertMatchesDb(day2);
    }

    @Test
    @DisplayName("跨天后首笔写入：afterCommit 只标 dirty 不重建/不增量，下一次读触发重建且不双计")
    void firstWriteAfterMidnight_marksDirtyThenNextReadRebuilds() throws Exception {
        LocalDate day1 = LocalDate.now();
        BorrowRecord rec1 = borrowService.borrow(3L, 5L);
        assertEquals(1, tracker.todayBorrow());
        assertEquals(9, tracker.totalRecords());

        LocalDate day2 = day1.plusDays(1);
        clock.setDate(day2); // 仅推进 Clock，不调用任何 tracker 读接口

        // 业务服务仍按系统时钟写 borrow_date=day1，而 tracker 以 Clock 的 day2 为“今日”：
        // afterCommit 内发现跨天 → 不重建、不增量，只标记 dirtyRebuild=true（下一次读再重建）
        BorrowRecord rec2 = borrowService.borrow(3L, 2L);
        assertTrue(booleanField(tracker, "dirtyRebuild"), "跨天写入的 afterCommit 只标 dirty");
        assertEquals(9, longField(tracker, "totalRecords"), "dirty 期间不得增量 total");
        assertEquals(1, longField(tracker, "todayBorrow"), "dirty 期间不得增量 todayBorrow");

        // 下一次读触发重建：快照包含两笔已提交行，计入一次且不会被回调重复计数
        assertEquals(10, tracker.totalRecords());
        assertEquals(6, tracker.onBorrow()); // 种子 4 + 两笔新借
        assertEquals(0, tracker.todayBorrow()); // day2 无借出（新行 borrow_date=day1）
        assertTrue(!booleanField(tracker, "dirtyRebuild"), "重建后 dirty 清除");
        assertMatchesDb(day2);
        assertEquals(10, tracker.totalRecords(), "重复读取不得双计");
        assertEquals(2, sqlCount("SELECT COUNT(*) FROM borrow_record WHERE id IN (?, ?)", rec1.getId(), rec2.getId()));
    }
}
