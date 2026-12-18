package com.library.stats;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.library.common.LoginUser;
import com.library.common.exception.BusinessException;
import com.library.dto.CompensateDTO;
import com.library.entity.BorrowRecord;
import com.library.mapper.BorrowRecordMapper;
import com.library.mapper.BorrowStatsMapper;
import com.library.service.BorrowService;
import com.library.service.FineService;
import com.library.service.StatsService;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 写穿统计计数器（BorrowStatsTracker）集成测试：真实 MySQL 测试库 library_db_junit + Spring 事务。
 * 覆盖：种子重建、借/还/续借/赔偿各路径与 DB SQL 逐项一致、回滚不计数、并发读写与对账、
 * 外部直接 SQL 改插删/库重置后的对账收敛、重建与在途提交竞态的防双计/防漏计。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("BorrowStatsTracker 写穿统计计数（真实 MySQL 测试库 + Spring 事务）")
class BorrowStatsTrackerIntegrationTest {

    private static final long READER_ZHANGSAN = 3L;
    private static final long BOOK_5 = 5L;

    @Autowired
    private BorrowService borrowService;

    @Autowired
    private FineService fineService;

    @Autowired
    private StatsService statsService;

    @Autowired
    private BorrowStatsTracker tracker;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BorrowRecordMapper borrowRecordMapper;

    @Autowired
    private BorrowStatsMapper borrowStatsMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetDbAndBaseline() {
        TestDb.reset();
        UserContext.set(new LoginUser(2L, "librarian01", "王采编", "LIBRARIAN"));
        reconcileFully();
    }

    @AfterEach
    void clearUserContext() {
        UserContext.clear();
    }

    /** 两轮对账：首轮刷新写入序号（或按 MAX(id) 重建），次轮空闲窗口全量重建，确保基线 = DB */
    private void reconcileFully() {
        tracker.reconcile();
        tracker.reconcile();
    }

    private long sqlCount(String sql, Object... args) {
        Long v = jdbc.queryForObject(sql, Long.class, args);
        return v == null ? 0L : v;
    }

    private Map<String, Long> sqlMonthCounts() {
        Map<String, Long> expected = new HashMap<>();
        jdbc.query("SELECT borrow_month, COUNT(*) AS cnt FROM borrow_record GROUP BY borrow_month",
                rs -> {
                    expected.put(rs.getString(1), rs.getLong(2));
                });
        return expected;
    }

    /** 断言 tracker / overview / page 快速路径 total / trend 与 DB SQL 逐项一致 */
    private void assertTrackerMatchesDb(LocalDate day) {
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record"), tracker.totalRecords(), "totalRecords");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 1"), tracker.onBorrow(), "onBorrow");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 2"), tracker.statusCount(2), "statusCount(2)");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 3"), tracker.statusCount(3), "statusCount(3)");
        assertEquals(0L, tracker.statusCount(9), "非法状态返回 0");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE borrow_date = ?", day),
                tracker.todayBorrow(), "todayBorrow");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 2 AND return_date = ?", day),
                tracker.todayReturn(), "todayReturn");
        assertEquals(sqlMonthCounts(), tracker.monthlyBorrowCounts(), "monthlyBorrowCounts");

        Map<String, Object> ov = statsService.overview();
        assertEquals(tracker.onBorrow(), ((Number) ov.get("onBorrow")).longValue(), "overview.onBorrow");
        assertEquals(tracker.todayBorrow(), ((Number) ov.get("todayBorrow")).longValue(), "overview.todayBorrow");
        assertEquals(tracker.todayReturn(), ((Number) ov.get("todayReturn")).longValue(), "overview.todayReturn");
        assertTrue(ov.get("onBorrow") instanceof Long, "overview.onBorrow 仍为 Long 类型");
        assertEquals(sqlCount("SELECT COUNT(*) FROM book WHERE deleted = 0"), ((Number) ov.get("bookKinds")).longValue());
        assertEquals(sqlCount("SELECT IFNULL(SUM(total_stock), 0) FROM book WHERE deleted = 0"),
                ((Number) ov.get("totalStock")).longValue());
        assertEquals(sqlCount("SELECT COUNT(*) FROM sys_user WHERE role = 'READER' AND deleted = 0"),
                ((Number) ov.get("readerCount")).longValue());

        IPage<BorrowRecord> all = borrowService.page(1, 5, null, null, null, null, null);
        assertEquals(tracker.totalRecords(), all.getTotal(), "page(无筛选).total");
        assertEquals(1, all.getCurrent());
        assertEquals(5, all.getSize());
        for (int status = 1; status <= 3; status++) {
            IPage<BorrowRecord> byStatus = borrowService.page(1, 5, null, status, null, null, null);
            assertEquals(tracker.statusCount(status), byStatus.getTotal(), "page(status=" + status + ").total");
        }

        YearMonth cursor = YearMonth.from(day).minusMonths(11);
        Map<String, Object> trend = statsService.trend();
        @SuppressWarnings("unchecked")
        List<String> months = (List<String>) trend.get("months");
        @SuppressWarnings("unchecked")
        List<Long> values = (List<Long>) trend.get("values");
        assertEquals(12, months.size());
        assertEquals(12, values.size());
        for (int i = 0; i < 12; i++) {
            assertEquals(cursor.getYear() + "年" + cursor.getMonthValue() + "月", months.get(i), "trend label");
            assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE borrow_month = ?", cursor.toString()),
                    values.get(i).longValue(), "trend " + cursor);
            cursor = cursor.plusMonths(1);
        }
    }

    // ======================= 初始化 / 种子一致 =======================

    @Test
    @DisplayName("启动/首次使用从 DB 全量重建：total/status/today/month 与种子 SQL 精确一致")
    void seedState_matchesDb_onStartupAndFirstUse() {
        assertEquals(8, tracker.totalRecords());
        assertEquals(4, tracker.onBorrow());
        assertEquals(3, tracker.statusCount(2));
        assertEquals(1, tracker.statusCount(3));
        assertEquals(0, tracker.todayBorrow());
        assertEquals(0, tracker.todayReturn());
        assertEquals(LocalDate.now(), tracker.today());
        assertTrackerMatchesDb(LocalDate.now());

        // 全新实例（模拟重启后的首次使用）懒加载重建也须与 DB 精确一致
        BorrowStatsTracker fresh = new BorrowStatsTracker(borrowRecordMapper, borrowStatsMapper,
                transactionManager, Clock.systemDefaultZone());
        long dbTotal = sqlCount("SELECT COUNT(*) FROM borrow_record");
        assertEquals(dbTotal, fresh.totalRecords());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 1"), fresh.onBorrow());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE borrow_date = ?", LocalDate.now()),
                fresh.todayBorrow());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 2 AND return_date = ?", LocalDate.now()),
                fresh.todayReturn());
        assertEquals(sqlMonthCounts(), fresh.monthlyBorrowCounts());
    }

    // ======================= 写路径：借 / 还 / 续借 / 赔偿 =======================

    @Test
    @DisplayName("借书：提交后 total/todayBorrow/当月/在借 +1，overview/trend/page 与 DB 一致")
    void borrow_updatesCounters_andMatchesSql() {
        YearMonth current = YearMonth.from(LocalDate.now());
        long monthBefore = tracker.monthlyBorrowCounts().getOrDefault(current.toString(), 0L);

        BorrowRecord rec = borrowService.borrow(READER_ZHANGSAN, BOOK_5);
        assertNotNull(rec.getId());

        assertEquals(9, tracker.totalRecords());
        assertEquals(5, tracker.onBorrow());
        assertEquals(1, tracker.todayBorrow());
        assertEquals(0, tracker.todayReturn());
        assertEquals(monthBefore + 1, tracker.monthlyBorrowCounts().getOrDefault(current.toString(), 0L),
                "当月计数应 +1");

        assertTrackerMatchesDb(LocalDate.now());
        @SuppressWarnings("unchecked")
        List<Long> values = (List<Long>) statsService.trend().get("values");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE borrow_month = ?", current.toString()),
                values.get(11).longValue(), "trend 当月值");
    }

    @Test
    @DisplayName("还书：提交后 todayReturn+1、在借-1、已还+1，与 DB 一致")
    void returnBook_updatesCounters_andMatchesSql() {
        borrowService.returnBook(1L);

        assertEquals(1, tracker.todayReturn());
        assertEquals(3, tracker.onBorrow());
        assertEquals(4, tracker.statusCount(2));
        assertEquals(8, tracker.totalRecords());
        assertTrackerMatchesDb(LocalDate.now());
    }

    @Test
    @DisplayName("续借：不改任何统计计数（仅应还日期/续借次数变化）")
    void renew_doesNotChangeCounters() {
        long total = tracker.totalRecords();
        long onBorrow = tracker.onBorrow();
        long todayBorrow = tracker.todayBorrow();
        long todayReturn = tracker.todayReturn();
        long status2 = tracker.statusCount(2);
        long status3 = tracker.statusCount(3);
        Map<String, Long> months = tracker.monthlyBorrowCounts();

        BorrowRecord renewed = borrowService.renew(1L);
        assertEquals(1, renewed.getRenewCount());

        assertEquals(total, tracker.totalRecords());
        assertEquals(onBorrow, tracker.onBorrow());
        assertEquals(todayBorrow, tracker.todayBorrow());
        assertEquals(todayReturn, tracker.todayReturn());
        assertEquals(status2, tracker.statusCount(2));
        assertEquals(status3, tracker.statusCount(3));
        assertEquals(months, tracker.monthlyBorrowCounts());
        assertTrackerMatchesDb(LocalDate.now());
    }

    @Test
    @DisplayName("赔偿登记：提交后在借-1、已赔偿+1，不改 todayReturn/total/当月")
    void compensate_updatesStatusCountersOnly() {
        long totalBefore = tracker.totalRecords();
        long todayBorrowBefore = tracker.todayBorrow();
        long todayReturnBefore = tracker.todayReturn();
        Map<String, Long> monthsBefore = tracker.monthlyBorrowCounts();

        CompensateDTO dto = new CompensateDTO();
        dto.setRecordId(1L);
        dto.setAmount(new BigDecimal("15.00"));
        dto.setType(2);
        dto.setRemark("junit 破损赔偿");
        fineService.compensate(dto);

        assertEquals(totalBefore, tracker.totalRecords());
        assertEquals(todayBorrowBefore, tracker.todayBorrow());
        assertEquals(todayReturnBefore, tracker.todayReturn());
        assertEquals(monthsBefore, tracker.monthlyBorrowCounts());
        assertEquals(3, tracker.onBorrow());
        assertEquals(2, tracker.statusCount(3));
        assertEquals(3, tracker.statusCount(2));
        assertTrackerMatchesDb(LocalDate.now());
    }

    // ======================= 回滚不计数 =======================

    @Test
    @DisplayName("还书事务回滚（图书已逻辑删除）不改变任何计数")
    void returnBookRollback_doesNotChangeCounters() {
        long total = tracker.totalRecords();
        long onBorrow = tracker.onBorrow();
        long todayReturn = tracker.todayReturn();
        long status2 = tracker.statusCount(2);

        jdbc.update("UPDATE book SET deleted = 1 WHERE id = 1");
        assertThrows(BusinessException.class, () -> borrowService.returnBook(1L));

        assertEquals(total, tracker.totalRecords());
        assertEquals(onBorrow, tracker.onBorrow());
        assertEquals(todayReturn, tracker.todayReturn());
        assertEquals(status2, tracker.statusCount(2));
        assertTrackerMatchesDb(LocalDate.now());
    }

    @Test
    @DisplayName("borrow insert 后抛异常回滚：不计数、不留 pending（afterCompletion 清理）")
    void borrowInsertThenThrow_rollbackDoesNotCount() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        long totalBefore = tracker.totalRecords();
        long todayBorrowBefore = tracker.todayBorrow();
        long onBorrowBefore = tracker.onBorrow();

        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            BorrowRecord r = new BorrowRecord();
            r.setUserId(READER_ZHANGSAN);
            r.setBookId(BOOK_5);
            r.setBorrowDate(LocalDate.now());
            r.setDueDate(LocalDate.now().plusDays(30));
            r.setStatus(1);
            r.setRenewCount(0);
            borrowRecordMapper.insert(r);
            tracker.trackBorrow(r.getId(), r.getBorrowDate());
            throw new IllegalStateException("模拟 insert 后抛异常回滚");
        }));

        assertEquals(totalBefore, tracker.totalRecords());
        assertEquals(todayBorrowBefore, tracker.todayBorrow());
        assertEquals(onBorrowBefore, tracker.onBorrow());
        assertTrackerMatchesDb(LocalDate.now());
    }

    @Test
    @DisplayName("状态更新后抛异常回滚（还书路径）：不计数")
    void returnUpdateThenThrow_rollbackDoesNotCount() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        long todayReturnBefore = tracker.todayReturn();
        long onBorrowBefore = tracker.onBorrow();
        long status2Before = tracker.statusCount(2);

        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            borrowRecordMapper.update(null, new LambdaUpdateWrapper<BorrowRecord>()
                    .eq(BorrowRecord::getId, 1L)
                    .set(BorrowRecord::getStatus, 2)
                    .set(BorrowRecord::getReturnDate, LocalDate.now()));
            tracker.trackReturn(1L, LocalDate.now());
            throw new IllegalStateException("模拟 update 后抛异常回滚");
        }));

        assertEquals(todayReturnBefore, tracker.todayReturn());
        assertEquals(onBorrowBefore, tracker.onBorrow());
        assertEquals(status2Before, tracker.statusCount(2));
        assertTrackerMatchesDb(LocalDate.now());
    }

    // ======================= 分页快速路径与回退 =======================

    @Test
    @DisplayName("page：无筛选/仅状态走计数器 total；关键词/读者/日期等其余筛选与 myPage 保持原 SQL")
    void page_fastPathAndFilteredFallback() {
        IPage<BorrowRecord> all = borrowService.page(1, 3, null, null, null, null, null);
        assertEquals(8, all.getTotal());
        assertEquals(3, all.getRecords().size());

        assertEquals(4, borrowService.page(1, 10, null, 1, null, null, null).getTotal());
        assertEquals(3, borrowService.page(1, 10, null, 2, null, null, null).getTotal());
        assertEquals(1, borrowService.page(1, 10, null, 3, null, null, null).getTotal());
        // 非法状态：回退原 SQL count
        assertEquals(0, borrowService.page(1, 10, null, 9, null, null, null).getTotal());

        // 越界页 total 仍由计数器给出
        IPage<BorrowRecord> beyond = borrowService.page(99, 10, null, null, null, null, null);
        assertEquals(8, beyond.getTotal());
        assertTrue(beyond.getRecords().isEmpty());

        // keyword（原 SQL）：张三（id=3）共 3 条（1,2,3）
        assertEquals(3, borrowService.page(1, 10, "张三", null, null, null, null).getTotal());
        // 状态 + keyword 组合：仍走原 SQL，张三在借 2 条（1,2）
        assertEquals(2, borrowService.page(1, 10, "张三", 1, null, null, null).getTotal());
        // userId 筛选（原 SQL）
        assertEquals(3, borrowService.page(1, 10, null, null, READER_ZHANGSAN, null, null).getTotal());
        // 日期范围筛选（原 SQL）：种子无今日借出
        assertEquals(0, borrowService.page(1, 10, null, null, null, LocalDate.now(), LocalDate.now()).getTotal());
        // myPage 保持原 SQL
        assertEquals(3, borrowService.myPage(1, 10, null, READER_ZHANGSAN, false).getTotal());
        assertEquals(2, borrowService.myPage(1, 10, 1, READER_ZHANGSAN, false).getTotal());

        // 借书后快速路径立即反映
        borrowService.borrow(READER_ZHANGSAN, BOOK_5);
        assertEquals(9, borrowService.page(1, 10, null, null, null, null, null).getTotal());
        assertEquals(5, borrowService.page(1, 10, null, 1, null, null, null).getTotal());
        assertTrackerMatchesDb(LocalDate.now());
    }

    // ======================= 并发 =======================

    @Test
    @DisplayName("并发借/还 + 并发对账：计数与 DB SQL 逐项一致（不双计、不漏计）")
    void concurrentBorrowReturnWithReconcile_matchesSql() throws Exception {
        int threads = 4;
        int loops = 4;
        for (int i = 0; i < threads; i++) {
            jdbc.update("INSERT INTO sys_user (username, password, real_name, role, reader_no, gender, phone, status, borrowed_count, borrow_limit) "
                            + "VALUES (?, 'x', ?, 'READER', ?, 1, ?, 1, 0, 20)",
                    "junit_stats_u" + i, "统计并发读者" + i, "R2026900" + i, "1380000900" + i);
            jdbc.update("INSERT INTO book (isbn, title, author, category_id, publisher_id, total_stock, stock, borrow_count) "
                            + "VALUES (?, ?, 'junit', 1, 1, 100, 100, 0)",
                    "978000000090" + i, "统计并发图书" + i);
        }
        List<Long> userIds = jdbc.queryForList(
                "SELECT id FROM sys_user WHERE username LIKE 'junit_stats_u%' ORDER BY id", Long.class);
        List<Long> bookIds = jdbc.queryForList(
                "SELECT id FROM book WHERE isbn LIKE '978000000090%' ORDER BY id", Long.class);
        assertEquals(threads, userIds.size());
        assertEquals(threads, bookIds.size());

        ExecutorService pool = Executors.newFixedThreadPool(threads + 1);
        CyclicBarrier barrier = new CyclicBarrier(threads + 1);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean stop = new AtomicBoolean(false);
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                long uid = userIds.get(t);
                long bid = bookIds.get(t);
                writers.add(pool.submit(() -> {
                    try {
                        barrier.await(10, TimeUnit.SECONDS);
                        for (int i = 0; i < loops; i++) {
                            BorrowRecord rec = borrowService.borrow(uid, bid);
                            borrowService.returnBook(rec.getId());
                        }
                    } catch (Throwable e) {
                        errors.add(e);
                    }
                }));
            }
            Future<?> reconciler = pool.submit(() -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                    while (!stop.get()) {
                        tracker.reconcile();
                        Thread.sleep(1);
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            for (Future<?> f : writers) {
                f.get(120, TimeUnit.SECONDS);
            }
            stop.set(true);
            reconciler.get(30, TimeUnit.SECONDS);
        } finally {
            stop.set(true);
            pool.shutdownNow();
        }

        assertTrue(errors.isEmpty(), () -> "并发阶段出现异常：" + errors);
        assertEquals(8 + threads * loops, tracker.totalRecords());
        assertEquals(4, tracker.onBorrow()); // 全部归还，回到种子在借数
        assertEquals(3 + threads * loops, tracker.statusCount(2));
        assertEquals(threads * loops, tracker.todayBorrow());
        assertEquals(threads * loops, tracker.todayReturn());
        assertTrackerMatchesDb(LocalDate.now());

        // 再对账两轮，确认无残留漂移
        reconcileFully();
        assertTrackerMatchesDb(LocalDate.now());
    }

    // ======================= 外部 SQL 变更 / 对账 =======================

    @Test
    @DisplayName("外部 SQL 改插删后：MAX(id) 不一致立即安全重建；空闲窗口全量重算收敛；库重置可检出")
    void externalSqlChanges_convergeAfterReconcile() {
        LocalDate today = LocalDate.now();

        // 1) 外部插入（不经应用）：MAX(id) 8 -> 9 不一致 → 对账立即重建
        jdbc.update("INSERT INTO borrow_record (user_id, book_id, borrow_date, due_date, status, renew_count) "
                        + "VALUES (3, 1, ?, ?, 1, 0)",
                Date.valueOf(today), Date.valueOf(today.plusDays(30)));
        tracker.reconcile();
        assertTrackerMatchesDb(today);
        assertEquals(9, tracker.totalRecords());
        assertEquals(1, tracker.todayBorrow());

        // 2) 外部改为已还（不改 MAX(id)，上轮重建后处于空闲窗口 → 一轮对账全量重算收敛）
        long externalId = sqlCount("SELECT MAX(id) FROM borrow_record");
        jdbc.update("UPDATE borrow_record SET status = 2, return_date = ? WHERE id = ?",
                Date.valueOf(today), externalId);
        tracker.reconcile();
        assertTrackerMatchesDb(today);
        assertEquals(1, tracker.todayReturn());
        assertEquals(4, tracker.onBorrow());
        assertEquals(4, tracker.statusCount(2));

        // 3) 外部删除（同样不改 MAX(id)，空闲窗口收敛）
        jdbc.update("DELETE FROM borrow_record WHERE id = ?", externalId);
        tracker.reconcile();
        assertTrackerMatchesDb(today);
        assertEquals(8, tracker.totalRecords());
        assertEquals(0, tracker.todayBorrow());
        assertEquals(0, tracker.todayReturn());

        // 4) 有写入活动时本轮不覆盖计数；写入停止后的空闲周期全量重算收敛
        borrowService.borrow(READER_ZHANGSAN, BOOK_5); // 应用写：id=10?（auto_increment 延续），writeSeq++
        long staleTotal = tracker.totalRecords();
        jdbc.update("DELETE FROM borrow_record WHERE id = 8"); // 外部删一行，MAX(id) 不变
        assertEquals(staleTotal, tracker.totalRecords());
        tracker.reconcile(); // 本轮检测到写入活动：不重算，只刷新序号
        assertEquals(staleTotal, tracker.totalRecords());
        tracker.reconcile(); // 下轮空闲：全量重算收敛
        assertTrackerMatchesDb(today);

        // 5) 库被重置（种子回到 id 1..8）：MAX(id) 与 lastId 不一致 → 对账重建
        borrowService.borrow(READER_ZHANGSAN, 2L);
        TestDb.reset();
        tracker.reconcile();
        assertEquals(8, tracker.totalRecords());
        assertEquals(4, tracker.onBorrow());
        assertTrackerMatchesDb(today);
    }

    // ======================= 重建与在途提交竞态 =======================

    @Test
    @DisplayName("重建与未提交事务竞态：快照未见该行 → 提交后回调补计，不漏计")
    void rebuildSnapshotMissesUncommittedInsert_thenCommitApplies() {
        LocalDate today = LocalDate.now();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        AtomicLong insertedId = new AtomicLong();
        tx.executeWithoutResult(status -> {
            BorrowRecord r = new BorrowRecord();
            r.setUserId(READER_ZHANGSAN);
            r.setBookId(BOOK_5);
            r.setBorrowDate(today);
            r.setDueDate(today.plusDays(30));
            r.setStatus(1);
            r.setRenewCount(0);
            borrowRecordMapper.insert(r);
            insertedId.set(r.getId());
            tracker.trackBorrow(r.getId(), today); // 事务内登记 pending（尚未提交）
            tracker.rebuildNow();                  // 重建快照看不到未提交行 → 不把它计入
            assertEquals(8, tracker.totalRecords(), "未提交期间重建应只看到已提交行");
        });
        assertTrue(insertedId.get() > 0);
        assertEquals(9, tracker.totalRecords(), "提交后写穿回调必须补计");
        assertEquals(1, tracker.todayBorrow());
        assertTrackerMatchesDb(today);
    }

    @Test
    @DisplayName("重建与已提交事务竞态：快照已计入新行 → 写穿回调按 id 幂等跳过，不双计")
    void rebuildSnapshotSeesCommittedInsert_thenCallbackSkips() {
        LocalDate today = LocalDate.now();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            BorrowRecord r = new BorrowRecord();
            r.setUserId(READER_ZHANGSAN);
            r.setBookId(BOOK_5);
            r.setBorrowDate(today);
            r.setDueDate(today.plusDays(30));
            r.setStatus(1);
            r.setRenewCount(0);
            borrowRecordMapper.insert(r);
            // 先注册"提交后立刻重建"的同步器（afterCommit 按注册顺序执行），再登记写穿事件：
            // 提交后重建先跑，快照看到已提交新行并把该 id 记入 skipIds；随后写穿回调必须跳过增量
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    tracker.rebuildNow();
                }
            });
            tracker.trackBorrow(r.getId(), today);
        });
        assertEquals(9, tracker.totalRecords(), "重建已计入新行，回调不得重复 +1");
        assertEquals(1, tracker.todayBorrow());
        assertEquals(5, tracker.onBorrow());
        assertTrackerMatchesDb(today);
    }
}
