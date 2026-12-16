package com.library.service;

import com.library.common.LoginUser;
import com.library.common.exception.BusinessException;
import com.library.entity.BorrowRecord;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.UserContext;
import com.library.vo.ReturnResultVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 借阅核心不变量集成测试：真实 MySQL 测试库（library_db_junit，绝不触碰 library_db）
 * + 完整 Spring 事务栈，每次测试前用 docs/04 重置种子。
 *
 * 只断言「不变量」：库存/在借数/流水三者一致、拒绝时零写入、异常回滚、并发只成功一笔。
 * 端到端 HTTP 行为仍由 test/ 下的 Python 套件覆盖，两层不重复。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("BorrowService 核心不变量（真实 MySQL 测试库 + Spring 事务）")
class BorrowServiceIntegrationTest {

    // 种子数据（docs/04）：张三=正常读者(在借2册,无欠费)；李四=冻结；赵六=有逾期未还
    private static final long READER_ZHANGSAN = 3L;
    private static final long READER_FROZEN_LISI = 4L;
    private static final long READER_OVERDUE_ZHAOLIU = 6L;

    @Autowired
    private BorrowService borrowService;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetDbAndActAsLibrarian() {
        TestDb.reset();
        // 与线上一致：业务写操作的审计日志取 UserContext 里的操作人（馆员）
        UserContext.set(new LoginUser(2L, "librarian01", "王采编", "LIBRARIAN"));
    }

    @AfterEach
    void clearUserContext() {
        UserContext.clear();
    }

    private Integer intOf(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private BusinessException expectBusinessFailure(String messagePart, Executable action) {
        BusinessException e = assertThrows(BusinessException.class, action);
        assertTrue(e.getMessage() != null && e.getMessage().contains(messagePart),
                "异常信息应包含「" + messagePart + "」，实际：" + e.getMessage());
        return e;
    }

    // ======================= 借书 =======================

    @Test
    @DisplayName("借书成功：库存-1、借阅次数+1、读者在借数+1、借款流水落库并留痕")
    void borrow_success_updatesStockBorrowCountAndReaderCount() {
        BorrowRecord rec = borrowService.borrow(READER_ZHANGSAN, 5L);

        assertNotNull(rec.getId());
        assertEquals(LocalDate.now().plusDays(30), rec.getDueDate());
        assertEquals(1, rec.getStatus());
        assertEquals(0, rec.getRenewCount());
        assertEquals("万历十五年", rec.getBookTitle());

        assertEquals(0, intOf("SELECT stock FROM book WHERE id = 5"));
        assertEquals(46, intOf("SELECT borrow_count FROM book WHERE id = 5"));
        assertEquals(3, intOf("SELECT borrowed_count FROM sys_user WHERE id = 3"));
        assertEquals(1, intOf("SELECT COUNT(*) FROM borrow_record WHERE user_id = 3 AND book_id = 5 AND status = 1"));
        assertEquals(1, intOf("SELECT COUNT(*) FROM operation_log WHERE operation = 'BORROW' AND detail LIKE '%万历十五年%'"));
    }

    @Test
    @DisplayName("库存为 0：拒绝借书，且不产生任何写入")
    void borrow_failsWhenStockIsZero_withoutSideEffects() {
        expectBusinessFailure("库存不足", () -> borrowService.borrow(READER_ZHANGSAN, 3L));

        assertEquals(0, intOf("SELECT stock FROM book WHERE id = 3"));
        assertEquals(200, intOf("SELECT borrow_count FROM book WHERE id = 3"));
        assertEquals(2, intOf("SELECT borrowed_count FROM sys_user WHERE id = 3"));
        assertEquals(8, intOf("SELECT COUNT(*) FROM borrow_record"));
        assertEquals(3, intOf("SELECT COUNT(*) FROM operation_log"));
    }

    @Test
    @DisplayName("借阅达到上限：拒绝借书，库存不变")
    void borrow_failsWhenBorrowLimitReached() {
        jdbc.update("UPDATE sys_user SET borrow_limit = 2 WHERE id = 3"); // 在借 2 = 上限 2

        expectBusinessFailure("借阅已达上限", () -> borrowService.borrow(READER_ZHANGSAN, 5L));

        assertEquals(1, intOf("SELECT stock FROM book WHERE id = 5"));
        assertEquals(2, intOf("SELECT borrowed_count FROM sys_user WHERE id = 3"));
    }

    @Test
    @DisplayName("同一读者同一本书重复在借：拒绝")
    void borrow_failsWhenSameBookAlreadyBorrowed() {
        expectBusinessFailure("请勿重复借阅", () -> borrowService.borrow(READER_ZHANGSAN, 1L));

        assertEquals(7, intOf("SELECT stock FROM book WHERE id = 1"));
    }

    @Test
    @DisplayName("冻结读者：拒绝借书")
    void borrow_failsWhenReaderFrozen() {
        expectBusinessFailure("账号已冻结", () -> borrowService.borrow(READER_FROZEN_LISI, 2L));

        assertEquals(3, intOf("SELECT stock FROM book WHERE id = 2"));
    }

    @Test
    @DisplayName("有逾期未还图书的读者：拒绝借书")
    void borrow_failsWhenReaderHasOverdueBook() {
        expectBusinessFailure("逾期未还", () -> borrowService.borrow(READER_OVERDUE_ZHAOLIU, 2L));

        assertEquals(3, intOf("SELECT stock FROM book WHERE id = 2"));
    }

    @Test
    @DisplayName("并发借书：两线程同抢最后一册，恰好一笔成功（条件更新防超借）")
    void borrow_concurrent_lastCopyOnlyOneSucceeds() throws Exception {
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, reader_no, gender, phone, status, borrowed_count) "
                + "VALUES ('junit_concurrent', 'x', '并发读者', 'READER', 'R20269999', 1, '13800009999', 1, 0)");
        Long otherReader = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'junit_concurrent'", Long.class);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            Future<Boolean> f1 = pool.submit(() -> tryBorrow(barrier, READER_ZHANGSAN, 5L));
            Future<Boolean> f2 = pool.submit(() -> tryBorrow(barrier, otherReader, 5L));
            int success = (f1.get(30, TimeUnit.SECONDS) ? 1 : 0) + (f2.get(30, TimeUnit.SECONDS) ? 1 : 0);
            assertEquals(1, success, "并发抢最后一册应恰好一笔成功");
        } finally {
            pool.shutdownNow();
        }

        assertEquals(0, intOf("SELECT stock FROM book WHERE id = 5"));
        assertEquals(46, intOf("SELECT borrow_count FROM book WHERE id = 5"));
        assertEquals(2, intOf("SELECT COUNT(*) FROM borrow_record WHERE book_id = 5 AND status = 1")); // 种子 1 + 新增 1
        assertEquals(3, intOf("SELECT COALESCE(SUM(borrowed_count), 0) FROM sys_user WHERE id IN (3, ?)", otherReader));
    }

    private boolean tryBorrow(CyclicBarrier barrier, long userId, long bookId) throws Exception {
        barrier.await(5, TimeUnit.SECONDS);
        try {
            borrowService.borrow(userId, bookId);
            return true;
        } catch (BusinessException e) {
            return false;
        }
    }

    // ======================= 还书 =======================

    @Test
    @DisplayName("还书成功（未逾期）：库存+1、在借数-1、流水置已还，不产生罚金")
    void returnBook_success_restoresStockAndReaderCount() {
        ReturnResultVO vo = borrowService.returnBook(1L);

        assertEquals(0, vo.getOverdueDays());
        assertNull(vo.getFineAmount());
        assertEquals(2, intOf("SELECT status FROM borrow_record WHERE id = 1"));
        assertEquals(Date.valueOf(LocalDate.now()).toLocalDate(),
                jdbc.queryForObject("SELECT return_date FROM borrow_record WHERE id = 1", Date.class).toLocalDate());
        assertEquals(8, intOf("SELECT stock FROM book WHERE id = 1"));
        assertEquals(1, intOf("SELECT borrowed_count FROM sys_user WHERE id = 3"));
        assertEquals(3, intOf("SELECT COUNT(*) FROM fine_record"));
        assertEquals(1, intOf("SELECT COUNT(*) FROM operation_log WHERE operation = 'RETURN' AND detail LIKE '%深入理解计算机系统%'"));
    }

    @Test
    @DisplayName("逾期归还：按 DATEDIFF 天数生成未缴罚金并回补库存")
    void returnBook_overdue_createsFineByOverdueDays() {
        // 种子记录 5：赵六借《万历十五年》，应还日期 = 今天 - 24 天
        ReturnResultVO vo = borrowService.returnBook(5L);

        assertEquals(24, vo.getOverdueDays());
        assertNotNull(vo.getFineAmount());
        assertEquals(0, vo.getFineAmount().compareTo(new BigDecimal("12.00")),
                "24 天 × 0.5 元/天 = 12.00，实际 " + vo.getFineAmount());

        assertEquals(2, intOf("SELECT status FROM borrow_record WHERE id = 5"));
        assertEquals(2, intOf("SELECT stock FROM book WHERE id = 5"));
        assertEquals(0, intOf("SELECT borrowed_count FROM sys_user WHERE id = 6"));
        BigDecimal fineAmount = jdbc.queryForObject(
                "SELECT amount FROM fine_record WHERE borrow_id = 5 AND user_id = 6 AND type = 1 AND status = 1",
                BigDecimal.class);
        assertEquals(0, fineAmount.compareTo(new BigDecimal("12.00")));
        assertEquals(1, intOf("SELECT COUNT(*) FROM notification WHERE type = 4")); // 未缴罚金提醒
    }

    @Test
    @DisplayName("图书已被逻辑删除：还书整笔回滚（流水退回在借、库存不在借数不变）")
    void returnBook_rollsBack_whenBookLogicallyDeleted() {
        int returnLogsBefore = intOf("SELECT COUNT(*) FROM operation_log WHERE operation = 'RETURN'");
        jdbc.update("UPDATE book SET deleted = 1 WHERE id = 1");

        expectBusinessFailure("已被删除", () -> borrowService.returnBook(1L));

        assertEquals(1, intOf("SELECT status FROM borrow_record WHERE id = 1"));
        assertNull(jdbc.queryForObject("SELECT return_date FROM borrow_record WHERE id = 1", Date.class));
        assertEquals(7, intOf("SELECT stock FROM book WHERE id = 1"));
        assertEquals(2, intOf("SELECT borrowed_count FROM sys_user WHERE id = 3"));
        assertEquals(returnLogsBefore, intOf("SELECT COUNT(*) FROM operation_log WHERE operation = 'RETURN'"));
    }

    @Test
    @DisplayName("读者已被逻辑删除：还书整笔回滚（流水退回在借、库存与在借数不变）")
    void returnBook_rollsBack_whenReaderLogicallyDeleted() {
        jdbc.update("UPDATE sys_user SET deleted = 1 WHERE id = 3");

        expectBusinessFailure("借阅用户已被删除", () -> borrowService.returnBook(1L));

        assertEquals(1, intOf("SELECT status FROM borrow_record WHERE id = 1"));
        assertNull(jdbc.queryForObject("SELECT return_date FROM borrow_record WHERE id = 1", Date.class));
        assertEquals(7, intOf("SELECT stock FROM book WHERE id = 1"));
        assertEquals(2, intOf("SELECT borrowed_count FROM sys_user WHERE id = 3"));
    }

    @Test
    @DisplayName("已归还的记录再次还书：拒绝（防重复还书）")
    void returnBook_failsWhenAlreadyReturned() {
        expectBusinessFailure("已归还", () -> borrowService.returnBook(3L));

        assertEquals(6, intOf("SELECT stock FROM book WHERE id = 6"));
    }

    // ======================= 续借 =======================

    @Test
    @DisplayName("续借成功：应还日期 +30 天、续借次数置 1")
    void renew_success_extendsDueDateBy30Days() {
        LocalDate beforeDue = jdbc.queryForObject("SELECT due_date FROM borrow_record WHERE id = 1", Date.class).toLocalDate();

        BorrowRecord rec = borrowService.renew(1L);

        assertEquals(beforeDue.plusDays(30), rec.getDueDate());
        assertEquals(1, rec.getRenewCount());
        LocalDate dbDue = jdbc.queryForObject("SELECT due_date FROM borrow_record WHERE id = 1", Date.class).toLocalDate();
        assertEquals(beforeDue.plusDays(30), dbDue);
        assertEquals(1, intOf("SELECT renew_count FROM borrow_record WHERE id = 1"));
        assertEquals(1, intOf("SELECT COUNT(*) FROM operation_log WHERE operation = 'RENEW'"));
    }

    @Test
    @DisplayName("已逾期记录：拒绝续借")
    void renew_failsWhenOverdue() {
        expectBusinessFailure("已逾期", () -> borrowService.renew(5L));

        assertEquals(0, intOf("SELECT renew_count FROM borrow_record WHERE id = 5"));
    }

    @Test
    @DisplayName("已续借过一次：拒绝再次续借")
    void renew_failsWhenAlreadyRenewed() {
        jdbc.update("UPDATE borrow_record SET renew_count = 1 WHERE id = 1");

        expectBusinessFailure("仅可续借一次", () -> borrowService.renew(1L));

        assertEquals(1, intOf("SELECT renew_count FROM borrow_record WHERE id = 1"));
    }

    @Test
    @DisplayName("有未缴罚金：拒绝续借（与借书同一口径）")
    void renew_failsWhenUnpaidFineExists() {
        jdbc.update("INSERT INTO fine_record (user_id, borrow_id, amount, type, status, remark) "
                + "VALUES (3, 3, 0.50, 1, 1, 'junit未缴罚金')");

        expectBusinessFailure("未缴罚金", () -> borrowService.renew(2L));

        assertEquals(0, intOf("SELECT renew_count FROM borrow_record WHERE id = 2"));
    }

    @Test
    @DisplayName("图书已有有效预约：拒绝续借（防止队首被无限期拖延）")
    void renew_failsWhenBookHasActiveReservation() {
        jdbc.update("INSERT INTO reservation (book_id, user_id, status, queue_no) VALUES (4, 5, 1, 1)");

        expectBusinessFailure("已有读者预约", () -> borrowService.renew(2L));

        assertEquals(0, intOf("SELECT renew_count FROM borrow_record WHERE id = 2"));
    }

    @Test
    @DisplayName("读者续借他人记录：越权拒绝（403）")
    void renew_failsForbidden_whenReaderRenewsOthersRecord() {
        UserContext.set(new LoginUser(5L, "reader003", "王五", "READER"));

        BusinessException e = expectBusinessFailure("没有权限", () -> borrowService.renew(1L));

        assertEquals(403, e.getCode());
        assertEquals(0, intOf("SELECT renew_count FROM borrow_record WHERE id = 1"));
    }
}
