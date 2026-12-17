package com.library.service;

import com.alibaba.excel.EasyExcel;
import com.library.common.Result;
import com.library.common.exception.BusinessException;
import com.library.controller.BookController;
import com.library.dto.BookDTO;
import com.library.dto.BookImportRow;
import com.library.dto.UserDTO;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.UserContext;
import com.library.vo.BookImportResultVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Excel 导入健壮性回归（真实 MySQL 测试库）：
 * 1) 单行数值单元格转换失败只影响该行，合法行正常入库；
 * 2) 全部行转换失败仍返回导入结果而非 400；损坏文件仍整体拒绝；
 * 3) 空行不会导致后续错误提示行号前移；
 * 4) 带时间且单数字月/日的日期可解析，非法日期仍报格式错误；
 * 5) 出版日期/借阅证有效期年份范围校验在服务层拦截并转为行级错误或业务异常；
 * 6) 既有导入行为（无真实行号、数字字符串、空行跳过、100 条错误明细上限）保持兼容。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("Excel 导入健壮性回归（真实 MySQL 测试库 + EasyExcel 真实读写）")
class BookImportRobustnessIntegrationTest {

    private static final String XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final List<String> HEADERS = List.of(
            "ISBN", "书名", "作者", "分类", "出版社", "出版日期", "定价", "总册数", "可借册数", "馆藏位置", "简介");

    @Autowired
    private BookController bookController;

    @Autowired
    private BookService bookService;

    @Autowired
    private UserService userService;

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

    private String firstCategory() {
        return jdbc.queryForObject(
                "SELECT name FROM category WHERE deleted = 0 ORDER BY id LIMIT 1", String.class);
    }

    private String firstPublisher() {
        return jdbc.queryForObject(
                "SELECT name FROM publisher WHERE deleted = 0 ORDER BY id LIMIT 1", String.class);
    }

    /** 固定 11 列的导入行，允许 null 单元格。 */
    private List<Object> excelRow(String isbn, String title, String author, String publishDate,
                                  Object price, Object totalStock, Object stock) {
        return Arrays.asList(isbn, title, author, firstCategory(), firstPublisher(),
                publishDate, price, totalStock, stock, "A区-1排", "导入测试");
    }

    private List<Object> blankExcelRow() {
        return Arrays.asList(new Object[11]);
    }

    private byte[] writeXlsx(List<List<Object>> rows) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<List<String>> head = HEADERS.stream().map(List::of).toList();
        EasyExcel.write(out).head(head).sheet("图书导入模板").doWrite(rows);
        return out.toByteArray();
    }

    private MockMultipartFile xlsxFile(byte[] bytes) {
        return new MockMultipartFile("file", "import.xlsx", XLSX_CONTENT_TYPE, bytes);
    }

    private BookImportRow serviceRow(String isbn, String publishDate) {
        BookImportRow row = new BookImportRow();
        row.setIsbn(isbn);
        row.setTitle("服务层导入测试书");
        row.setAuthor("测试作者");
        row.setCategoryName(firstCategory());
        row.setPublisherName(firstPublisher());
        row.setPublishDate(publishDate);
        row.setTotalStock(1);
        row.setStock(1);
        return row;
    }

    private int bookCount(String isbn) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM book WHERE isbn = ? AND deleted = 0", Integer.class, isbn);
        return n == null ? 0 : n;
    }

    private String publishDateOf(String isbn) {
        return jdbc.queryForObject(
                "SELECT DATE_FORMAT(publish_date, '%Y-%m-%d') FROM book WHERE isbn = ? AND deleted = 0",
                String.class, isbn);
    }

    private BookDTO bookDto(String isbn, LocalDate publishDate) {
        BookDTO dto = new BookDTO();
        dto.setIsbn(isbn);
        dto.setTitle("日期范围测试图书");
        dto.setAuthor("测试作者");
        dto.setCategoryId(1L);
        dto.setPublisherId(1L);
        dto.setPublishDate(publishDate);
        dto.setTotalStock(2);
        dto.setStock(2);
        return dto;
    }

    private UserDTO readerDto(String username, LocalDate validUntil) {
        UserDTO dto = new UserDTO();
        dto.setUsername(username);
        dto.setPassword("abc12345");
        dto.setRealName("有效期测试读者");
        dto.setRole("READER");
        dto.setGender(1);
        dto.setValidUntil(validUntil);
        return dto;
    }

    private UserDTO userUpdateDto(Long id, String realName, LocalDate validUntil) {
        UserDTO dto = new UserDTO();
        dto.setId(id);
        dto.setRealName(realName);
        dto.setRole("READER");
        dto.setGender(1);
        dto.setValidUntil(validUntil);
        return dto;
    }

    @Test
    @DisplayName("F1 混合行：数值转换失败只记该行错误，合法字符串数字行正常入库")
    void f1_mixedValidAndConvertFailedRows() {
        String validIsbn = "9787999900101";
        String badIsbn = "9787999900102";
        byte[] bytes = writeXlsx(List.of(
                excelRow(validIsbn, "导入合法书", "测试作者", "2024-01-05", "45.50", "2", "2"),
                excelRow(badIsbn, "总册数非数字", "测试作者", "2024-01-05", "30", "十", "1")));

        Result<BookImportResultVO> res = bookController.importBooks(xlsxFile(bytes));

        assertEquals(200, res.getCode(), "单行转换失败不应拒绝整份文件");
        assertEquals("导入完成：成功 1 本，失败 1 行", res.getMsg());
        BookImportResultVO data = res.getData();
        assertNotNull(data);
        assertEquals(2, data.getTotal());
        assertEquals(1, data.getSuccess());
        assertEquals(1, data.getFailed());
        assertEquals(1, data.getErrors().size(), "错误明细：" + data.getErrors());
        String err = data.getErrors().get(0);
        assertTrue(err.contains("第 3 行"), "错误应指向 Excel 第 3 行，实际：" + err);
        assertTrue(err.contains("总册数"), "错误应包含列名「总册数」，实际：" + err);
        assertTrue(err.contains("数值格式不正确"), "错误应说明数值格式不正确，实际：" + err);

        assertEquals(1, bookCount(validIsbn), "合法行应已入库");
        assertEquals(0, bookCount(badIsbn), "转换失败行不应入库");
        assertEquals("2024-01-05", publishDateOf(validIsbn));
        assertEquals(2, jdbc.queryForObject(
                "SELECT total_stock FROM book WHERE isbn = ? AND deleted = 0", Integer.class, validIsbn));
        assertEquals(2, jdbc.queryForObject(
                "SELECT stock FROM book WHERE isbn = ? AND deleted = 0", Integer.class, validIsbn));
        BigDecimal price = jdbc.queryForObject(
                "SELECT price FROM book WHERE isbn = ? AND deleted = 0", BigDecimal.class, validIsbn);
        assertEquals(0, new BigDecimal("45.50").compareTo(price), "字符串定价应正常转换入库");
        String audit = jdbc.queryForObject(
                "SELECT detail FROM operation_log WHERE operation = 'BOOK_IMPORT' ORDER BY id DESC LIMIT 1",
                String.class);
        assertTrue(audit != null && audit.contains("共 2 行，成功 1 本，失败 1 行"),
                "审计日志统计应包含解析期错误行，实际：" + audit);
    }

    @Test
    @DisplayName("F1 全部行转换失败：返回导入结果而非 400「未读取到数据行」")
    void f1_allRowsConvertFailed() {
        String badIsbn = "9787999900103";
        byte[] bytes = writeXlsx(List.of(
                excelRow(badIsbn, "全部失败行", "测试作者", "2024-01-05", "30", "十", "1")));

        Result<BookImportResultVO> res = bookController.importBooks(xlsxFile(bytes));

        assertEquals(200, res.getCode());
        assertEquals("导入完成：成功 0 本，失败 1 行", res.getMsg());
        BookImportResultVO data = res.getData();
        assertNotNull(data);
        assertEquals(1, data.getTotal());
        assertEquals(0, data.getSuccess());
        assertEquals(1, data.getFailed());
        assertEquals(1, data.getErrors().size(), "错误明细：" + data.getErrors());
        String err = data.getErrors().get(0);
        assertTrue(err.contains("第 2 行"), "错误应指向 Excel 第 2 行，实际：" + err);
        assertTrue(err.contains("总册数"), "错误应包含列名「总册数」，实际：" + err);
        assertEquals(0, bookCount(badIsbn));
        String audit = jdbc.queryForObject(
                "SELECT detail FROM operation_log WHERE operation = 'BOOK_IMPORT' ORDER BY id DESC LIMIT 1",
                String.class);
        assertTrue(audit != null && audit.contains("共 1 行，成功 0 本，失败 1 行"),
                "全解析失败时审计日志仍应记录统计，实际：" + audit);
    }

    @Test
    @DisplayName("F1 定价列转换失败：错误列名映射为「定价」")
    void f1_priceConvertFailedMapsColumnName() {
        String badIsbn = "9787999900104";
        byte[] bytes = writeXlsx(List.of(
                excelRow(badIsbn, "定价非数字", "测试作者", "2024-01-05", "abc", "1", "1")));

        Result<BookImportResultVO> res = bookController.importBooks(xlsxFile(bytes));

        assertEquals(200, res.getCode());
        BookImportResultVO data = res.getData();
        assertNotNull(data);
        assertEquals(1, data.getTotal());
        assertEquals(1, data.getFailed());
        assertEquals(1, data.getErrors().size(), "错误明细：" + data.getErrors());
        String err = data.getErrors().get(0);
        assertTrue(err.contains("第 2 行"), "错误应指向 Excel 第 2 行，实际：" + err);
        assertTrue(err.contains("定价"), "错误应包含列名「定价」，实际：" + err);
        assertEquals(0, bookCount(badIsbn));
    }

    @Test
    @DisplayName("F1 非 Excel 内容：解析异常仍按解析失败整体拒绝")
    void f1_invalidFileContentStillRejected() {
        byte[] plainText = "this is not an excel workbook".getBytes(StandardCharsets.UTF_8);
        byte[] randomBytes = new byte[]{0x13, 0x37, (byte) 0xFF, 0x00, 0x42, 0x7F, 0x01, (byte) 0x99};
        for (byte[] content : List.of(plainText, randomBytes)) {
            MockMultipartFile badFile = new MockMultipartFile("file", "bad.xlsx", XLSX_CONTENT_TYPE, content);
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> bookController.importBooks(badFile));
            assertEquals("Excel 解析失败，请使用系统模板并检查文件格式", ex.getMessage());
        }
    }

    @Test
    @DisplayName("F3 真实行号：中间空行不会使后续错误提示行号前移")
    void f3_blankRowKeepsRealRowNumbers() {
        String validIsbn = "9787999900111";
        String badDateIsbn = "9787999900112";
        byte[] bytes = writeXlsx(List.of(
                excelRow(validIsbn, "空行前合法书", "测试作者", "2024-01-05", "20", "1", "1"),
                blankExcelRow(),
                excelRow(badDateIsbn, "坏日期行", "测试作者", "2020-13-40", "20", "1", "1"),
                excelRow("ABC", "坏ISBN行", "测试作者", "2024-01-05", "20", "1", "1")));

        Result<BookImportResultVO> res = bookController.importBooks(xlsxFile(bytes));

        assertEquals(200, res.getCode());
        BookImportResultVO data = res.getData();
        assertNotNull(data);
        assertEquals(3, data.getTotal(), "空行不计入总行数");
        assertEquals(1, data.getSuccess());
        assertEquals(2, data.getFailed());
        assertEquals(2, data.getErrors().size(), "错误明细：" + data.getErrors());
        assertTrue(data.getErrors().stream().anyMatch(e ->
                        e.startsWith("第 4 行：") && e.contains("出版日期格式应为 yyyy-MM-dd")),
                "坏日期行应为第 4 行，实际：" + data.getErrors());
        assertTrue(data.getErrors().stream().anyMatch(e ->
                        e.startsWith("第 5 行：") && e.contains("ISBN 格式不正确")),
                "空行后的坏 ISBN 行应为第 5 行，实际：" + data.getErrors());
        assertTrue(data.getErrors().stream().noneMatch(e -> e.startsWith("第 3 行：")),
                "不应出现前移后的第 3 行错误，实际：" + data.getErrors());
        assertEquals(1, bookCount(validIsbn));
        assertEquals(0, bookCount(badDateIsbn));
    }

    @Test
    @DisplayName("F4 日期解析：带时间且单数字月/日、斜杠/点号格式均可解析，非法日期仍报格式错误")
    void f4_dateStringsWithTimeAreParsed() {
        BookImportRow r1 = serviceRow("9787999900121", "2024/1/5 0:00:00");
        BookImportRow r2 = serviceRow("9787999900122", "2024/1/15 0:00:00");
        BookImportRow r3 = serviceRow("9787999900123", "2024.1.5 0:00:00");
        BookImportRow r4 = serviceRow("9787999900124", "2024-01-05 00:00:00");
        BookImportRow bad = serviceRow("9787999900125", "2020-13-40");

        BookImportResultVO data = bookService.importBooks(List.of(r1, r2, r3, r4, bad));

        assertEquals(5, data.getTotal());
        assertEquals(4, data.getSuccess());
        assertEquals(1, data.getFailed());
        assertEquals(1, data.getErrors().size(), "错误明细：" + data.getErrors());
        assertTrue(data.getErrors().get(0).startsWith("第 6 行：")
                        && data.getErrors().get(0).contains("出版日期格式应为 yyyy-MM-dd"),
                "坏日期行应按旧回退序号报第 6 行，实际：" + data.getErrors());
        assertEquals("2024-01-05", publishDateOf("9787999900121"));
        assertEquals("2024-01-15", publishDateOf("9787999900122"));
        assertEquals("2024-01-05", publishDateOf("9787999900123"));
        assertEquals("2024-01-05", publishDateOf("9787999900124"));
        assertEquals(0, bookCount("9787999900125"));
    }

    @Test
    @DisplayName("F5 出版日期范围：导入行级失败不整批回滚，add/update 抛业务异常且不写库")
    void f5_publishDateRangeValidated() {
        String badImportIsbn = "9787999900131";
        String goodImportIsbn = "9787999900132";
        BookImportRow badRow = serviceRow(badImportIsbn, "0001-01-01");
        BookImportRow goodRow = serviceRow(goodImportIsbn, "2024-05-01");

        BookImportResultVO importResult = bookService.importBooks(List.of(badRow, goodRow));

        assertEquals(2, importResult.getTotal());
        assertEquals(1, importResult.getSuccess());
        assertEquals(1, importResult.getFailed());
        assertEquals(1, importResult.getErrors().size(), "错误明细：" + importResult.getErrors());
        String importErr = importResult.getErrors().get(0);
        assertTrue(importErr.contains("第 2 行"), "错误应指向第 2 行，实际：" + importErr);
        assertTrue(importErr.contains("出版日期需在 1000-01-01 至 9999-12-31 之间"),
                "错误应包含日期范围提示，实际：" + importErr);
        assertEquals(0, bookCount(badImportIsbn), "超范围日期行不应入库");
        assertEquals(1, bookCount(goodImportIsbn), "同批合法行应正常入库");
        assertEquals("2024-05-01", publishDateOf(goodImportIsbn));

        String badAddIsbn = "9787999900133";
        BusinessException addEx = assertThrows(BusinessException.class,
                () -> bookService.add(bookDto(badAddIsbn, LocalDate.of(1, 1, 1))));
        assertTrue(addEx.getMessage().contains("出版日期需在 1000-01-01 至 9999-12-31 之间"),
                "add 应抛日期范围提示，实际：" + addEx.getMessage());
        assertEquals(400, addEx.getCode(), "参数范围错误应使用参数错误业务码");
        assertEquals(0, bookCount(badAddIsbn), "超范围日期不应写入");

        String maxIsbn = "9787999900134";
        bookService.add(bookDto(maxIsbn, LocalDate.of(9999, 12, 31)));
        assertEquals(1, bookCount(maxIsbn), "9999-12-31 应允许新增");
        assertEquals("9999-12-31", publishDateOf(maxIsbn));
        Long maxId = jdbc.queryForObject(
                "SELECT id FROM book WHERE isbn = ? AND deleted = 0", Long.class, maxIsbn);

        BusinessException updateEx = assertThrows(BusinessException.class,
                () -> bookService.update(maxId, bookDto(maxIsbn, LocalDate.of(1, 1, 1))));
        assertTrue(updateEx.getMessage().contains("出版日期需在 1000-01-01 至 9999-12-31 之间"),
                "update 应抛日期范围提示，实际：" + updateEx.getMessage());
        assertEquals(400, updateEx.getCode(), "参数范围错误应使用参数错误业务码");
        assertEquals("9999-12-31", publishDateOf(maxIsbn), "校验失败后库内出版日期应保持原值");

        bookService.update(maxId, bookDto(maxIsbn, LocalDate.of(9999, 12, 31)));
        assertEquals("9999-12-31", publishDateOf(maxIsbn), "9999-12-31 应允许编辑");
    }

    @Test
    @DisplayName("F5 借阅证有效期范围：add/update 年份越界抛业务异常且不写库，过去/未来日期允许")
    void f5_validUntilRangeValidated() {
        String badUsername = "badvalid";
        BusinessException addEx = assertThrows(BusinessException.class,
                () -> userService.add(readerDto(badUsername, LocalDate.of(1, 1, 1))));
        assertTrue(addEx.getMessage().contains("借阅证有效期需在 1000-01-01 至 9999-12-31 之间"),
                "add 应抛有效期范围提示，实际：" + addEx.getMessage());
        assertEquals(400, addEx.getCode(), "参数范围错误应使用参数错误业务码");
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username = ?", Integer.class, badUsername),
                "超范围有效期不应写入用户");

        String username = "pastvalid";
        userService.add(readerDto(username, LocalDate.of(2020, 1, 1)));
        Long userId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username = ? AND deleted = 0", Long.class, username);
        assertNotNull(userId);
        assertEquals("2020-01-01", jdbc.queryForObject(
                "SELECT DATE_FORMAT(valid_until, '%Y-%m-%d') FROM sys_user WHERE id = ?",
                String.class, userId), "过去日期应允许保存");

        BusinessException updateEx = assertThrows(BusinessException.class,
                () -> userService.update(userUpdateDto(userId, "不应生效", LocalDate.of(1, 1, 1))));
        assertTrue(updateEx.getMessage().contains("借阅证有效期需在 1000-01-01 至 9999-12-31 之间"),
                "update 应抛有效期范围提示，实际：" + updateEx.getMessage());
        assertEquals(400, updateEx.getCode(), "参数范围错误应使用参数错误业务码");
        assertEquals("2020-01-01", jdbc.queryForObject(
                "SELECT DATE_FORMAT(valid_until, '%Y-%m-%d') FROM sys_user WHERE id = ?",
                String.class, userId), "校验失败后库内有效期应保持原值");
        assertEquals("有效期测试读者", jdbc.queryForObject(
                "SELECT real_name FROM sys_user WHERE id = ?", String.class, userId),
                "校验失败后其它字段也不应被更新");

        userService.update(userUpdateDto(userId, "有效期测试读者", LocalDate.of(9999, 12, 31)));
        assertEquals("9999-12-31", jdbc.queryForObject(
                "SELECT DATE_FORMAT(valid_until, '%Y-%m-%d') FROM sys_user WHERE id = ?",
                String.class, userId), "9999-12-31 应允许保存");
    }

    @Test
    @DisplayName("既有行为回归：1 参导入无 rowNo 行、空行跳过与回退行号、字符串数字正常转换")
    void regression_existingImportBehavior() {
        BookImportRow valid1 = serviceRow("9787999900141", "2024-01-01");
        BookImportRow blank = new BookImportRow();
        BookImportRow valid2 = serviceRow("9787999900142", "2024-01-02");
        BookImportRow invalid = serviceRow("bad-isbn", "2024-01-03");

        BookImportResultVO data = bookService.importBooks(List.of(valid1, blank, valid2, invalid));

        assertEquals(3, data.getTotal(), "空行应跳过不计入总行数");
        assertEquals(2, data.getSuccess());
        assertEquals(1, data.getFailed());
        assertEquals(1, data.getErrors().size(), "错误明细：" + data.getErrors());
        assertTrue(data.getErrors().get(0).startsWith("第 5 行：")
                        && data.getErrors().get(0).contains("ISBN 格式不正确"),
                "无 rowNo 时应保持旧自增口径（空行也占序号），实际：" + data.getErrors());
        assertEquals(1, bookCount("9787999900141"));
        assertEquals(1, bookCount("9787999900142"));
        assertEquals(0, bookCount("bad-isbn"));

        byte[] bytes = writeXlsx(List.of(
                excelRow("9787999900143", "字符串数字一", "测试作者", "2024-01-05", "12.50", "3", "3"),
                excelRow("9787999900144", "数字单元格二", "测试作者", "2024-01-05", 30, 4, 4)));
        Result<BookImportResultVO> res = bookController.importBooks(xlsxFile(bytes));
        assertEquals(200, res.getCode());
        assertEquals("导入完成：成功 2 本，失败 0 行", res.getMsg());
        assertEquals(2, res.getData().getTotal());
        assertEquals(2, res.getData().getSuccess());
        assertEquals(0, res.getData().getFailed());
        assertTrue(res.getData().getErrors().isEmpty());
        assertEquals(3, jdbc.queryForObject(
                "SELECT total_stock FROM book WHERE isbn = '9787999900143' AND deleted = 0", Integer.class));
        assertEquals(3, jdbc.queryForObject(
                "SELECT stock FROM book WHERE isbn = '9787999900143' AND deleted = 0", Integer.class));
        assertEquals(4, jdbc.queryForObject(
                "SELECT total_stock FROM book WHERE isbn = '9787999900144' AND deleted = 0", Integer.class));
        assertEquals(4, jdbc.queryForObject(
                "SELECT stock FROM book WHERE isbn = '9787999900144' AND deleted = 0", Integer.class));
    }

    @Test
    @DisplayName("解析期错误明细上限 100 条：总计与失败数仍按实际错误行统计并给出省略提示")
    void parseErrors_cappedAt100WithAccurateTotals() {
        List<List<Object>> rows = new ArrayList<>();
        for (int i = 0; i < 105; i++) {
            rows.add(excelRow(String.format("97879999%05d", 10000 + i), "批量坏行" + i,
                    "测试作者", "2024-01-05", "20", "十", "1"));
        }
        String validIsbn = "9787999900199";
        rows.add(excelRow(validIsbn, "批量中的合法行", "测试作者", "2024-01-05", "20", "1", "1"));

        Result<BookImportResultVO> res = bookController.importBooks(xlsxFile(writeXlsx(rows)));

        assertEquals(200, res.getCode());
        BookImportResultVO data = res.getData();
        assertNotNull(data);
        assertEquals(106, data.getTotal());
        assertEquals(1, data.getSuccess());
        assertEquals(105, data.getFailed());
        assertEquals(101, data.getErrors().size(), "应保留 100 条明细 + 1 条省略提示");
        assertTrue(data.getErrors().get(0).contains("第 2 行"), "首条错误应为第 2 行：" + data.getErrors().get(0));
        assertTrue(data.getErrors().get(99).startsWith("第 101 行："),
                "第 100 条错误应为第 101 行，实际：" + data.getErrors().get(99));
        assertEquals("……其余 5 条失败明细已省略", data.getErrors().get(100));
        assertEquals(1, bookCount(validIsbn));
        assertEquals(0, bookCount("9787999910000"));
    }
}
