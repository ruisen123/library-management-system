package com.library.stats;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.library.common.LoginUser;
import com.library.common.exception.BusinessException;
import com.library.dto.BookDTO;
import com.library.dto.CompensateDTO;
import com.library.entity.Book;
import com.library.entity.BorrowRecord;
import com.library.mapper.BorrowRecordMapper;
import com.library.mapper.BorrowStatsMapper;
import com.library.service.BookService;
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
import java.lang.reflect.Field;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    private BookService bookService;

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

    /** 基线对齐：reconcile() 处理 MAX(id)/dirty，reconcileIdleNow() 强制全量重建，确保基线 = DB */
    private void reconcileFully() {
        tracker.reconcile();
        tracker.reconcileIdleNow();
    }

    /** 反射取 tracker 内部锁：用于确定性地制造"afterCommit 回调等待 lock 时第二个事务已提交"的 H1 竞态 */
    private static Object trackerLock(BorrowStatsTracker target) throws Exception {
        Field f = BorrowStatsTracker.class.getDeclaredField("lock");
        f.setAccessible(true);
        return f.get(target);
    }

    private static boolean dirtyFlag(BorrowStatsTracker target) throws Exception {
        Field f = BorrowStatsTracker.class.getDeclaredField("dirtyRebuild");
        f.setAccessible(true);
        return f.getBoolean(target);
    }

    private static long rawTotal(BorrowStatsTracker target) throws Exception {
        Field f = BorrowStatsTracker.class.getDeclaredField("totalRecords");
        f.setAccessible(true);
        return f.getLong(target);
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
        for (Long bookId : jdbc.queryForList("SELECT id FROM book ORDER BY id", Long.class)) {
            assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE book_id = ? AND status IN (1,3)", bookId),
                    tracker.heldCountByBook(bookId), "heldCountByBook(" + bookId + ")");
        }
        assertEquals(0L, tracker.heldCountByBook(999999L), "不存在的图书 held 返回 0");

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

    // ======================= 按书 held 计数（在借+已赔偿） =======================

    @Test
    @DisplayName("heldCountByBook：借+1、还-1、赔偿不变，多书互不影响且与 DB 一致")
    void heldCountByBook_tracksBorrowReturnCompensateAndMultipleBooks() {
        LocalDate today = LocalDate.now();
        assertEquals(2, tracker.heldCountByBook(BOOK_5));
        assertEquals(1, tracker.heldCountByBook(1L));
        assertEquals(0, tracker.heldCountByBook(2L));

        BorrowRecord rec5 = borrowService.borrow(READER_ZHANGSAN, BOOK_5);
        assertEquals(3, tracker.heldCountByBook(BOOK_5), "借书 held +1");
        assertEquals(1, tracker.heldCountByBook(1L), "其它书不受影响");
        assertTrackerMatchesDb(today);

        borrowService.borrow(READER_ZHANGSAN, 2L);
        assertEquals(1, tracker.heldCountByBook(2L), "另一本书独立计数");
        assertEquals(3, tracker.heldCountByBook(BOOK_5), "多书互不影响");
        assertTrackerMatchesDb(today);

        borrowService.returnBook(rec5.getId());
        assertEquals(2, tracker.heldCountByBook(BOOK_5), "还书 held -1");
        assertEquals(1, tracker.heldCountByBook(2L));
        assertTrackerMatchesDb(today);

        CompensateDTO dto = new CompensateDTO();
        dto.setRecordId(1L);
        dto.setAmount(new BigDecimal("15.00"));
        dto.setType(2);
        dto.setRemark("junit held 赔偿不变");
        fineService.compensate(dto);
        assertEquals(1, tracker.heldCountByBook(1L), "BORROWING→COMPENSATED 仍计入 held");
        assertEquals(2, tracker.heldCountByBook(BOOK_5));
        assertEquals(1, tracker.heldCountByBook(2L));
        assertTrackerMatchesDb(today);
    }

    @Test
    @DisplayName("heldCountByBook：重建/外部 SQL 插入删除/空闲重算后与 SQL COUNT 一致")
    void heldCountByBook_rebuildAndExternalChanges_matchSql() {
        LocalDate today = LocalDate.now();
        // 新实例首次读：懒加载重建
        BorrowStatsTracker fresh = new BorrowStatsTracker(borrowRecordMapper, borrowStatsMapper,
                transactionManager, Clock.systemDefaultZone());
        assertEquals(2, fresh.heldCountByBook(BOOK_5));
        assertEquals(1, fresh.heldCountByBook(1L));
        assertEquals(0, fresh.heldCountByBook(2L));

        // 外部插入（MAX(id) 变化）→ 读触发重建：book5 新增 status 1 与 status 3 两行，held 2→4
        jdbc.update("INSERT INTO borrow_record (user_id, book_id, borrow_date, due_date, status, renew_count) "
                        + "VALUES (3, 5, ?, ?, 1, 0)",
                Date.valueOf(today), Date.valueOf(today.plusDays(30)));
        long externalOne = sqlCount("SELECT MAX(id) FROM borrow_record");
        assertEquals(3, tracker.heldCountByBook(BOOK_5), "外部插入 status=1 后读触发重建");
        jdbc.update("INSERT INTO borrow_record (user_id, book_id, borrow_date, due_date, status, renew_count) "
                        + "VALUES (4, 5, ?, ?, 3, 0)",
                Date.valueOf(today), Date.valueOf(today.plusDays(30)));
        long externalTwo = sqlCount("SELECT MAX(id) FROM borrow_record");
        assertEquals(4, tracker.heldCountByBook(BOOK_5), "外部插入 status=3 后读触发重建");
        assertEquals(1, tracker.heldCountByBook(1L), "其它书不受影响");
        assertTrackerMatchesDb(today);

        // 外部 UPDATE（不改 MAX(id)）：reconcile 未到空闲间隔不重算，reconcileIdleNow 后收敛
        jdbc.update("UPDATE borrow_record SET status = 2, return_date = ? WHERE id = ?",
                Date.valueOf(today), externalOne);
        assertEquals(4, tracker.heldCountByBook(BOOK_5), "不改 MAX(id) 的 UPDATE 读路径不重算");
        tracker.reconcile();
        assertEquals(4, tracker.heldCountByBook(BOOK_5), "未到空闲间隔 reconcile 不重算");
        tracker.reconcileIdleNow();
        assertEquals(3, tracker.heldCountByBook(BOOK_5), "空闲全量重算后收敛");
        assertTrackerMatchesDb(today);

        // 外部 DELETE 最大 id 行（MAX(id) 回退）→ 读路径按 MAX 变化重建收敛
        jdbc.update("DELETE FROM borrow_record WHERE id = ?", externalTwo);
        assertEquals(2, tracker.heldCountByBook(BOOK_5), "外部删除最大 id 行后读触发重建");
        assertTrackerMatchesDb(today);

        // 新实例重建同样看到当前 DB 状态
        BorrowStatsTracker fresh2 = new BorrowStatsTracker(borrowRecordMapper, borrowStatsMapper,
                transactionManager, Clock.systemDefaultZone());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE book_id = ? AND status IN (1,3)", BOOK_5),
                fresh2.heldCountByBook(BOOK_5));
    }

    @Test
    @DisplayName("heldCountByBook：并发借/还/赔偿 + 并发对账后各书计数与 SQL 一致")
    void heldCountByBook_concurrentBorrowReturnCompensate_matchesSql() throws Exception {
        LocalDate today = LocalDate.now();
        int threads = 3;
        int loops = 4;
        // 每轮借书用独立读者：赔偿后该读者有未缴罚金会被禁止再借，避免后续轮次被业务规则拦截
        for (int i = 0; i < threads * loops; i++) {
            jdbc.update("INSERT INTO sys_user (username, password, real_name, role, reader_no, gender, phone, status, borrowed_count, borrow_limit) "
                            + "VALUES (?, 'x', ?, 'READER', ?, 1, ?, 1, 0, 50)",
                    "junit_held_u" + i, "held并发读者" + i,
                    String.format("R202691%02d", i), String.format("138000092%02d", i));
        }
        for (int i = 0; i < threads; i++) {
            jdbc.update("INSERT INTO book (isbn, title, author, category_id, publisher_id, total_stock, stock, borrow_count) "
                            + "VALUES (?, ?, 'junit', 1, 1, 100, 100, 0)",
                    "978000000091" + i, "held并发图书" + i);
        }
        List<Long> userIds = jdbc.queryForList(
                "SELECT id FROM sys_user WHERE username LIKE 'junit_held_u%' ORDER BY id", Long.class);
        List<Long> bookIds = jdbc.queryForList(
                "SELECT id FROM book WHERE isbn LIKE '978000000091%' ORDER BY id", Long.class);
        assertEquals(threads * loops, userIds.size());
        assertEquals(threads, bookIds.size());

        ExecutorService pool = Executors.newFixedThreadPool(threads + 1);
        CyclicBarrier barrier = new CyclicBarrier(threads + 1);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean stop = new AtomicBoolean(false);
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                long bid = bookIds.get(t);
                int tIndex = t;
                writers.add(pool.submit(() -> {
                    try {
                        barrier.await(10, TimeUnit.SECONDS);
                        for (int i = 0; i < loops; i++) {
                            long uid = userIds.get(tIndex * loops + i);
                            BorrowRecord rec = borrowService.borrow(uid, bid);
                            if ((i + tIndex) % 2 == 0) {
                                borrowService.returnBook(rec.getId());
                            } else {
                                CompensateDTO dto = new CompensateDTO();
                                dto.setRecordId(rec.getId());
                                dto.setAmount(new BigDecimal("10.00"));
                                dto.setType(2);
                                dto.setRemark("junit held 并发赔偿");
                                fineService.compensate(dto);
                            }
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
                        for (Long bid : bookIds) {
                            tracker.heldCountByBook(bid);
                        }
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
        for (Long bid : bookIds) {
            assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE book_id = ? AND status IN (1,3)", bid),
                    tracker.heldCountByBook(bid), "并发后 heldCountByBook(" + bid + ")");
        }
        assertTrackerMatchesDb(today);
        assertEquals(8 + threads * loops, tracker.totalRecords());
        reconcileFully();
        assertTrackerMatchesDb(today);
    }

    @Test
    @DisplayName("BookServiceImpl.update：库存自洽校验走 heldCountByBook，通过/拒绝与 SQL status IN (1,3) 计数等价")
    void bookUpdate_usesHeldCountForStockConsistency() {
        long heldBefore = sqlCount("SELECT COUNT(*) FROM borrow_record WHERE book_id = ? AND status IN (1,3)", BOOK_5);
        assertEquals(2, heldBefore);
        assertEquals(heldBefore, tracker.heldCountByBook(BOOK_5));
        Book book = bookService.getById(BOOK_5);
        int stockBefore = book.getStock();

        // total - stock == held → 通过
        bookService.update(BOOK_5, bookUpdateDto(BOOK_5, stockBefore + (int) heldBefore, stockBefore));
        assertEquals(stockBefore + (int) heldBefore, jdbc.queryForObject(
                "SELECT total_stock FROM book WHERE id = ?", Integer.class, BOOK_5));
        assertEquals(stockBefore, jdbc.queryForObject(
                "SELECT stock FROM book WHERE id = ?", Integer.class, BOOK_5));

        // total - stock != held → 拒绝，报错文案带 held 数
        BusinessException ex = assertThrows(BusinessException.class,
                () -> bookService.update(BOOK_5, bookUpdateDto(BOOK_5, stockBefore + (int) heldBefore - 1, stockBefore)));
        assertTrue(ex.getMessage().contains("馆藏册数不自洽"), "应按 held 计数拒绝，实际：" + ex.getMessage());
        assertTrue(ex.getMessage().contains("（" + heldBefore + "）"), "错误文案应带 held 数，实际：" + ex.getMessage());

        // 借书后 held 3、库存 0：通过/拒绝阈值随 held 计数同步变化
        borrowService.borrow(READER_ZHANGSAN, BOOK_5);
        long heldAfterBorrow = sqlCount("SELECT COUNT(*) FROM borrow_record WHERE book_id = ? AND status IN (1,3)", BOOK_5);
        assertEquals(3, heldAfterBorrow);
        assertEquals(heldAfterBorrow, tracker.heldCountByBook(BOOK_5));
        int stockAfterBorrow = jdbc.queryForObject("SELECT stock FROM book WHERE id = ?", Integer.class, BOOK_5);
        bookService.update(BOOK_5, bookUpdateDto(BOOK_5, stockAfterBorrow + (int) heldAfterBorrow, stockAfterBorrow));
        BusinessException ex2 = assertThrows(BusinessException.class,
                () -> bookService.update(BOOK_5, bookUpdateDto(BOOK_5, stockAfterBorrow + (int) heldAfterBorrow - 1, stockAfterBorrow)));
        assertTrue(ex2.getMessage().contains("（" + heldAfterBorrow + "）"), "错误文案应带最新 held 数，实际：" + ex2.getMessage());
    }

    private BookDTO bookUpdateDto(long id, int totalStock, int stock) {
        Book exist = bookService.getById(id);
        BookDTO dto = new BookDTO();
        dto.setIsbn(exist.getIsbn());
        dto.setTitle(exist.getTitle());
        dto.setAuthor(exist.getAuthor());
        dto.setCategoryId(exist.getCategoryId());
        dto.setPublisherId(exist.getPublisherId());
        dto.setPublishDate(exist.getPublishDate());
        dto.setPrice(exist.getPrice());
        dto.setLocation(exist.getLocation());
        dto.setCover(exist.getCover());
        dto.setDescription(exist.getDescription());
        dto.setTotalStock(totalStock);
        dto.setStock(stock);
        return dto;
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
            tracker.trackBorrow(r.getId(), r.getBorrowDate(), r.getBookId());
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
            tracker.trackReturn(1L, LocalDate.now(), 1L);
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
    @DisplayName("外部 SQL：INSERT/库重置使 MAX(id) 变化立即安全重建；不改 MAX(id) 的 UPDATE/DELETE 仅在空闲全量重算时收敛")
    void externalSqlChanges_convergeAfterReconcile() {
        LocalDate today = LocalDate.now();

        // 1) 外部插入（不经应用）：MAX(id) 8 -> 9 不一致 → 读路径立即感知并重建
        jdbc.update("INSERT INTO borrow_record (user_id, book_id, borrow_date, due_date, status, renew_count) "
                        + "VALUES (3, 1, ?, ?, 1, 0)",
                Date.valueOf(today), Date.valueOf(today.plusDays(30)));
        assertEquals(9, tracker.totalRecords(), "读路径 selectMaxId 不一致应立即重建");
        assertEquals(1, tracker.todayBorrow());
        assertTrackerMatchesDb(today);
        tracker.reconcile();
        assertTrackerMatchesDb(today);

        // 2) 外部改为已还（不改 MAX(id)）：空闲重算间隔未到，reconcile() 不重算；reconcileIdleNow() 后收敛
        long externalId = sqlCount("SELECT MAX(id) FROM borrow_record");
        jdbc.update("UPDATE borrow_record SET status = 2, return_date = ? WHERE id = ?",
                Date.valueOf(today), externalId);
        tracker.reconcile();
        assertEquals(0, tracker.todayReturn(), "未到空闲重算间隔 reconcile() 不应全量重算");
        assertEquals(5, tracker.onBorrow(), "未到空闲重算间隔 reconcile() 不应全量重算");
        assertEquals(3, tracker.statusCount(2), "未到空闲重算间隔 reconcile() 不应全量重算");
        tracker.reconcileIdleNow();
        assertTrackerMatchesDb(today);
        assertEquals(1, tracker.todayReturn());
        assertEquals(4, tracker.onBorrow());
        assertEquals(4, tracker.statusCount(2));

        // 3) 外部删除非最大 id 行（同样不改 MAX(id)=9）：reconcile() 不重算，reconcileIdleNow() 后收敛
        jdbc.update("DELETE FROM borrow_record WHERE id = 8"); // 种子行，非 MAX(id)
        assertEquals(9, tracker.totalRecords(), "不改 MAX(id) 的外部 DELETE 读路径不重建");
        tracker.reconcile();
        assertEquals(9, tracker.totalRecords(), "未到空闲重算间隔 reconcile() 不应重算");
        tracker.reconcileIdleNow();
        assertTrackerMatchesDb(today);
        assertEquals(8, tracker.totalRecords());
        assertEquals(1, tracker.todayBorrow());
        assertEquals(1, tracker.todayReturn());
        assertEquals(3, tracker.onBorrow());

        // 4) 有写入活动时 reconcile() 不触发全量重建（距上次写入未满 idleRecheckMs）；
        //    外部 DELETE 需空闲强制重算才能收敛
        borrowService.borrow(READER_ZHANGSAN, BOOK_5);
        long staleTotal = tracker.totalRecords();
        jdbc.update("DELETE FROM borrow_record WHERE id = 3"); // 外部删一行（无罚金引用），MAX(id) 不变
        assertEquals(staleTotal, tracker.totalRecords());
        tracker.reconcile(); // 有写入活动 + 未到空闲间隔：no-op
        assertEquals(staleTotal, tracker.totalRecords());
        tracker.reconcileIdleNow();
        assertTrackerMatchesDb(today);

        // 5) 库被重置（种子回到 id 1..8）：MAX(id) 与 lastId 不一致 → 下一次读/对账重建
        borrowService.borrow(READER_ZHANGSAN, 2L);
        TestDb.reset();
        assertEquals(8, tracker.totalRecords(), "库重置后读路径应由 MAX(id) 不一致感知并重建");
        assertEquals(4, tracker.onBorrow());
        assertTrackerMatchesDb(today);
    }

    @Test
    @DisplayName("空闲对账新语义：到间隔且无写入才全量重算，有写入活动延后；reconcileIdleNow 可立即强制重建")
    void idleRecheck_rebuildsOnlyWhenIdleAndIntervalElapsed() {
        LocalDate today = LocalDate.now();
        long idleMs = 1000L;
        AtomicLong now = new AtomicLong(1_000_000L);
        // 独立实例注入毫秒来源与空闲间隔，确定性验证空闲窗口（不依赖真实等待）
        BorrowStatsTracker t = new BorrowStatsTracker(borrowRecordMapper, borrowStatsMapper,
                transactionManager, Clock.systemDefaultZone(), idleMs, now::get);

        // 首次 reconcile：未初始化 → 重建建立基线，lastIdleRecheckAtMillis = now
        t.reconcile();
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record"), t.totalRecords());
        assertEquals(3, t.statusCount(2));

        // 外部 UPDATE（不改 MAX(id)）：距上次全量重建未到 idleMs → reconcile() 不重算
        jdbc.update("UPDATE borrow_record SET status = 2, return_date = ? WHERE id = 1", Date.valueOf(today));
        t.reconcile();
        assertEquals(0, t.todayReturn(), "未到空闲间隔不应重算");
        assertEquals(3, t.statusCount(2), "未到空闲间隔不应重算");
        now.addAndGet(idleMs - 1);
        t.reconcile();
        assertEquals(0, t.todayReturn(), "差 1ms 仍不应重算");
        // 到间隔且空闲（pending 空、距上次写入足够久）→ 全量重算收敛
        now.addAndGet(1);
        t.reconcile();
        assertEquals(1, t.todayReturn(), "到空闲间隔后 reconcile() 应全量重算收敛");
        assertEquals(4, t.statusCount(2));
        assertEquals(3, t.onBorrow());

        // 有写入活动：应用写成功后刷新 lastWriteAtMillis，即使 pending 已空也不立即重算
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
            t.trackBorrow(r.getId(), today, r.getBookId());
        });
        assertEquals(9, t.totalRecords());
        assertEquals(1, t.todayBorrow());
        long staleTotal = t.totalRecords();
        jdbc.update("DELETE FROM borrow_record WHERE id = 1"); // 外部删改，MAX(id) 不变
        now.addAndGet(500);
        t.reconcile(); // 距上次写入仅 500ms < idleMs → no-op
        assertEquals(staleTotal, t.totalRecords(), "距上次写入不足空闲间隔不应重算");
        assertEquals(1, t.todayReturn(), "有写入活动时外部 DELETE 不会立即收敛");
        now.addAndGet(idleMs - 500 - 1);
        t.reconcile(); // 999ms < idleMs → no-op
        assertEquals(staleTotal, t.totalRecords());
        now.addAndGet(1);
        t.reconcile(); // 距上次写入与上次空闲重算均达到 idleMs → 全量重算收敛
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record"), t.totalRecords());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 1"), t.onBorrow());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 2"), t.statusCount(2));
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 2 AND return_date = ?", today),
                t.todayReturn());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE borrow_date = ?", today),
                t.todayBorrow());
    }

    // ======================= 同记录回调重叠（H1）/ dirty 重建 =======================

    @Test
    @DisplayName("H1：同记录 BORROW→RETURN 回调重叠且重建快照同时计入两者时，各按事件 token 跳过，不双计/不漏计")
    void sameRecordBorrowReturnOverlap_matchesSql() throws Exception {
        LocalDate today = LocalDate.now();
        Object lock = trackerLock(tracker);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch borrowAfterCommit = new CountDownLatch(1);
        CountDownLatch returnAfterCommit = new CountDownLatch(1);
        AtomicLong recordId = new AtomicLong();
        AtomicReference<Throwable> errors = new AtomicReference<>();
        Future<?> borrowFuture = null;
        Future<?> returnFuture = null;
        try {
            synchronized (lock) {
                borrowFuture = pool.submit(() -> {
                    try {
                        tx.executeWithoutResult(status -> {
                            BorrowRecord r = new BorrowRecord();
                            r.setUserId(READER_ZHANGSAN);
                            r.setBookId(BOOK_5);
                            r.setBorrowDate(today);
                            r.setDueDate(today.plusDays(30));
                            r.setStatus(1);
                            r.setRenewCount(0);
                            borrowRecordMapper.insert(r);
                            recordId.set(r.getId());
                            // 先注册只负责发信号的同步器（afterCommit 按注册顺序执行），再登记写穿事件；
                            // 提交后写穿回调会阻塞在测试线程持有的 lock 上
                            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    borrowAfterCommit.countDown();
                                }
                            });
                            tracker.trackBorrow(r.getId(), today, r.getBookId());
                        });
                    } catch (Throwable t) {
                        errors.compareAndSet(null, t);
                    }
                });
                assertTrue(borrowAfterCommit.await(10, TimeUnit.SECONDS), "借书事务应已提交");
                returnFuture = pool.submit(() -> {
                    try {
                        tx.executeWithoutResult(status -> {
                            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    returnAfterCommit.countDown();
                                }
                            });
                            int rows = borrowRecordMapper.update(null, new LambdaUpdateWrapper<BorrowRecord>()
                                    .eq(BorrowRecord::getId, recordId.get())
                                    .set(BorrowRecord::getStatus, 2)
                                    .set(BorrowRecord::getReturnDate, today));
                            assertEquals(1, rows);
                            tracker.trackReturn(recordId.get(), today, BOOK_5);
                        });
                    } catch (Throwable t) {
                        errors.compareAndSet(null, t);
                    }
                });
                assertTrue(returnAfterCommit.await(10, TimeUnit.SECONDS), "还书事务应在借书回调等待 lock 期间提交");
                // 两个回调都阻塞在 lock 上时，在持锁线程内重入执行重建：快照同时计入 BORROW 与 RETURN
                tracker.rebuildNow();
            }
            borrowFuture.get(30, TimeUnit.SECONDS);
            returnFuture.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertNull(errors.get(), () -> "并发阶段出现异常：" + errors.get());
        assertTrackerMatchesDb(today);
        assertEquals(9, tracker.totalRecords());
        assertEquals(1, tracker.todayBorrow());
        assertEquals(1, tracker.todayReturn());
        assertEquals(4, tracker.onBorrow());
        assertEquals(4, tracker.statusCount(2));
    }

    @Test
    @DisplayName("H1：同记录 BORROW→COMPENSATE 回调重叠且重建快照同时计入两者时，各按事件 token 跳过，不双计/不漏计")
    void sameRecordBorrowCompensateOverlap_matchesSql() throws Exception {
        LocalDate today = LocalDate.now();
        Object lock = trackerLock(tracker);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch borrowAfterCommit = new CountDownLatch(1);
        CountDownLatch compensateAfterCommit = new CountDownLatch(1);
        AtomicLong recordId = new AtomicLong();
        AtomicReference<Throwable> errors = new AtomicReference<>();
        Future<?> borrowFuture = null;
        Future<?> compensateFuture = null;
        try {
            synchronized (lock) {
                borrowFuture = pool.submit(() -> {
                    try {
                        tx.executeWithoutResult(status -> {
                            BorrowRecord r = new BorrowRecord();
                            r.setUserId(READER_ZHANGSAN);
                            r.setBookId(BOOK_5);
                            r.setBorrowDate(today);
                            r.setDueDate(today.plusDays(30));
                            r.setStatus(1);
                            r.setRenewCount(0);
                            borrowRecordMapper.insert(r);
                            recordId.set(r.getId());
                            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    borrowAfterCommit.countDown();
                                }
                            });
                            tracker.trackBorrow(r.getId(), today, r.getBookId());
                        });
                    } catch (Throwable t) {
                        errors.compareAndSet(null, t);
                    }
                });
                assertTrue(borrowAfterCommit.await(10, TimeUnit.SECONDS), "借书事务应已提交");
                compensateFuture = pool.submit(() -> {
                    try {
                        tx.executeWithoutResult(status -> {
                            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    compensateAfterCommit.countDown();
                                }
                            });
                            int rows = borrowRecordMapper.update(null, new LambdaUpdateWrapper<BorrowRecord>()
                                    .eq(BorrowRecord::getId, recordId.get())
                                    .set(BorrowRecord::getStatus, 3));
                            assertEquals(1, rows);
                            tracker.trackCompensate(recordId.get(), BOOK_5);
                        });
                    } catch (Throwable t) {
                        errors.compareAndSet(null, t);
                    }
                });
                assertTrue(compensateAfterCommit.await(10, TimeUnit.SECONDS),
                        "赔偿事务应在借书回调等待 lock 期间提交");
                tracker.rebuildNow();
            }
            borrowFuture.get(30, TimeUnit.SECONDS);
            compensateFuture.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertNull(errors.get(), () -> "并发阶段出现异常：" + errors.get());
        assertTrackerMatchesDb(today);
        assertEquals(9, tracker.totalRecords());
        assertEquals(1, tracker.todayBorrow());
        assertEquals(0, tracker.todayReturn());
        assertEquals(4, tracker.onBorrow());
        assertEquals(3, tracker.statusCount(2));
        assertEquals(2, tracker.statusCount(3));
    }

    @Test
    @DisplayName("dirty 重建：未初始化实例写入提交后 afterCommit 只标 dirty 不增量，下一次读重建且不双计")
    void uninitializedAfterCommitMarksDirty_nextReadRebuildsWithoutDoubleCount() throws Exception {
        LocalDate today = LocalDate.now();
        BorrowStatsTracker fresh = new BorrowStatsTracker(borrowRecordMapper, borrowStatsMapper,
                transactionManager, Clock.systemDefaultZone());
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
            fresh.trackBorrow(r.getId(), today, r.getBookId());
        });

        assertTrue(dirtyFlag(fresh), "未初始化时 afterCommit 只标 dirty");
        assertEquals(0, rawTotal(fresh), "未初始化时 afterCommit 不得直接增量");
        // 下一次读触发重建：快照自然包含已提交的新行，且不会再次增量导致双计
        assertEquals(9, fresh.totalRecords());
        assertEquals(1, fresh.todayBorrow());
        assertEquals(5, fresh.onBorrow());
        assertFalse(dirtyFlag(fresh), "重建后 dirty 清除");
        assertEquals(9, fresh.totalRecords(), "重复读取不得双计");
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record"), fresh.totalRecords());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE status = 1"), fresh.onBorrow());
        assertEquals(sqlCount("SELECT COUNT(*) FROM borrow_record WHERE borrow_date = ?", today),
                fresh.todayBorrow());
        assertEquals(0, fresh.todayReturn());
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
            tracker.trackBorrow(r.getId(), today, r.getBookId()); // 事务内登记 pending（尚未提交）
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
            tracker.trackBorrow(r.getId(), today, r.getBookId());
        });
        assertEquals(9, tracker.totalRecords(), "重建已计入新行，回调不得重复 +1");
        assertEquals(1, tracker.todayBorrow());
        assertEquals(5, tracker.onBorrow());
        assertTrackerMatchesDb(today);
    }
}
