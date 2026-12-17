package com.library.service;

import com.library.common.exception.BusinessException;
import com.library.dto.BookDTO;
import com.library.dto.BookImportRow;
import com.library.mapper.CategoryMapper;
import com.library.mapper.PublisherMapper;
import com.library.service.impl.BookServiceImpl;
import com.library.service.impl.CategoryServiceImpl;
import com.library.service.impl.PublisherServiceImpl;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.UserContext;
import com.library.vo.BookImportResultVO;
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
import java.util.List;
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
 * 分类/出版社逻辑删除与图书引用并发回归（真实 MySQL 测试库 library_db_junit）：
 * 1) 分类删除在父行锁上与并发图书插入串行化，插入提交后删除必须看到图书并拒绝；
 * 2) 出版社删除同上；
 * 3) 图书新增在分类行锁上等待期间分类被逻辑删除，释放锁后必须看到 deleted=1 并拒绝；
 * 4) 顺序删除分类后 add / importBooks 均拒绝引用；
 * 5) 相关写方法隔离级别与 Mapper 锁 SQL 的元数据守卫。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("分类/出版社删除与图书引用并发回归（真实 MySQL 测试库 + Spring 事务）")
class CatalogRefConcurrencyIntegrationTest {

    @Autowired
    private CategoryService categoryService;

    @Autowired
    private PublisherService publisherService;

    @Autowired
    private BookService bookService;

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

    private Connection rawConn() throws Exception {
        String url = "jdbc:mysql://" + TestDb.HOST + ":" + TestDb.PORT + "/" + TestDb.NAME
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true";
        Connection c = DriverManager.getConnection(url, TestDb.USER, TestDb.PWD);
        c.setAutoCommit(false);
        return c;
    }

    /** 是否有事务正在等待指定表的行锁（确认目标线程确实阻塞在锁上，而非尚未开始）。 */
    private boolean waitingOnTableLock(String table) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM performance_schema.data_lock_waits w "
                        + "JOIN performance_schema.data_locks l ON w.BLOCKING_ENGINE_LOCK_ID = l.ENGINE_LOCK_ID "
                        + "WHERE l.OBJECT_NAME = ?", Integer.class, table);
        return n != null && n > 0;
    }

    private void awaitBlockedOn(Future<?> future, String table) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline && !waitingOnTableLock(table)) {
            Thread.sleep(20);
        }
        assertFalse(future.isDone(), "操作应在 " + table + " 父行锁上阻塞（新实现先取父行锁）");
        assertTrue(waitingOnTableLock(table), "应观测到等待 " + table + " 行锁");
    }

    private BookDTO newBookDto(String isbn, long categoryId, long publisherId) {
        BookDTO dto = new BookDTO();
        dto.setIsbn(isbn);
        dto.setTitle("并发测试图书");
        dto.setAuthor("测试作者");
        dto.setCategoryId(categoryId);
        dto.setPublisherId(publisherId);
        dto.setTotalStock(2);
        dto.setStock(2);
        return dto;
    }

    @Test
    @DisplayName("分类删除被并发图书插入挡回：删除阻塞在分类行锁，插入提交后删除看到图书并抛「该分类下存在图书」")
    void categoryDelete_blocksOnRowLock_andRejectsConcurrentBookInsert() throws Exception {
        Connection holder = rawConn();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<Void> future = null;
        try {
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT id FROM category WHERE id = 1 FOR UPDATE")) {
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "原始连接应能锁到分类 1");
                }
            }

            CountDownLatch started = new CountDownLatch(1);
            future = pool.submit(() -> {
                started.countDown();
                categoryService.delete(1L);
                return null;
            });
            assertTrue(started.await(5, TimeUnit.SECONDS), "删除线程应已启动");
            awaitBlockedOn(future, "category");

            // 持锁期间在同一原始连接插入引用该分类的图书并提交（同一事务已持分类行 X 锁，FK 检查可过）
            try (PreparedStatement ps = holder.prepareStatement(
                    "INSERT INTO book (isbn, title, author, category_id, publisher_id) "
                            + "VALUES ('9787999900001', '并发测试图书', '测试作者', 1, 1)")) {
                assertEquals(1, ps.executeUpdate(), "原始连接应能插入图书");
            }
            holder.commit();
            holder.close();
            holder = null;

            final Future<Void> deleteFuture = future;
            ExecutionException ex = assertThrows(ExecutionException.class,
                    () -> deleteFuture.get(10, TimeUnit.SECONDS), "删除应因并发插入的图书抛业务异常");
            assertTrue(ex.getCause() instanceof BusinessException,
                    "cause 应为 BusinessException，实际：" + ex.getCause());
            assertTrue(ex.getCause().getMessage() != null
                            && ex.getCause().getMessage().contains("该分类下存在图书"),
                    "异常信息应含「该分类下存在图书」，实际：" + ex.getCause().getMessage());
            assertEquals(0, intOf("SELECT deleted FROM category WHERE id = 1").intValue(),
                    "删除被拒后分类 1 不应被逻辑删除");
            assertEquals(1, intOf("SELECT COUNT(*) FROM book WHERE isbn = '9787999900001'").intValue(),
                    "并发插入的图书应已提交存在");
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
    @DisplayName("出版社删除被并发图书插入挡回：删除阻塞在出版社行锁，插入提交后删除看到图书并抛「该出版社名下存在图书」")
    void publisherDelete_blocksOnRowLock_andRejectsConcurrentBookInsert() throws Exception {
        Connection holder = rawConn();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<Void> future = null;
        try {
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT id FROM publisher WHERE id = 1 FOR UPDATE")) {
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "原始连接应能锁到出版社 1");
                }
            }

            CountDownLatch started = new CountDownLatch(1);
            future = pool.submit(() -> {
                started.countDown();
                publisherService.delete(1L);
                return null;
            });
            assertTrue(started.await(5, TimeUnit.SECONDS), "删除线程应已启动");
            awaitBlockedOn(future, "publisher");

            try (PreparedStatement ps = holder.prepareStatement(
                    "INSERT INTO book (isbn, title, author, category_id, publisher_id) "
                            + "VALUES ('9787999900002', '并发测试图书2', '测试作者', 1, 1)")) {
                assertEquals(1, ps.executeUpdate(), "原始连接应能插入图书");
            }
            holder.commit();
            holder.close();
            holder = null;

            final Future<Void> deleteFuture = future;
            ExecutionException ex = assertThrows(ExecutionException.class,
                    () -> deleteFuture.get(10, TimeUnit.SECONDS), "删除应因并发插入的图书抛业务异常");
            assertTrue(ex.getCause() instanceof BusinessException,
                    "cause 应为 BusinessException，实际：" + ex.getCause());
            assertTrue(ex.getCause().getMessage() != null
                            && ex.getCause().getMessage().contains("该出版社名下存在图书"),
                    "异常信息应含「该出版社名下存在图书」，实际：" + ex.getCause().getMessage());
            assertEquals(0, intOf("SELECT deleted FROM publisher WHERE id = 1").intValue(),
                    "删除被拒后出版社 1 不应被逻辑删除");
            assertEquals(1, intOf("SELECT COUNT(*) FROM book WHERE isbn = '9787999900002'").intValue(),
                    "并发插入的图书应已提交存在");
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
    @DisplayName("图书新增在父行被并发逻辑删除后拒绝：新增阻塞在分类行锁，分类 deleted=1 提交后抛「所选分类不存在」")
    void bookAdd_blocksOnCategoryLock_andRejectsConcurrentlyDeletedCategory() throws Exception {
        jdbc.update("INSERT INTO category (name) VALUES ('并发测试分类X')");
        Long newCategoryId = jdbc.queryForObject(
                "SELECT id FROM category WHERE name = '并发测试分类X'", Long.class);
        assertNotNull(newCategoryId, "应创建并发测试分类");

        BookDTO dto = newBookDto("9787999900003", newCategoryId, 1L);

        Connection holder = rawConn();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<Void> future = null;
        try {
            try (PreparedStatement ps = holder.prepareStatement(
                    "SELECT id FROM category WHERE id = ? FOR UPDATE")) {
                ps.setLong(1, newCategoryId);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "原始连接应能锁到新分类行");
                }
            }

            CountDownLatch started = new CountDownLatch(1);
            future = pool.submit(() -> {
                started.countDown();
                bookService.add(dto);
                return null;
            });
            assertTrue(started.await(5, TimeUnit.SECONDS), "新增线程应已启动");
            awaitBlockedOn(future, "category");

            // 持锁期间把分类逻辑删除并提交
            try (PreparedStatement ps = holder.prepareStatement(
                    "UPDATE category SET deleted = 1 WHERE id = ?")) {
                ps.setLong(1, newCategoryId);
                assertEquals(1, ps.executeUpdate(), "原始连接应能把分类置为已删");
            }
            holder.commit();
            holder.close();
            holder = null;

            final Future<Void> addFuture = future;
            ExecutionException ex = assertThrows(ExecutionException.class,
                    () -> addFuture.get(10, TimeUnit.SECONDS), "新增应因分类已被逻辑删除抛业务异常");
            assertTrue(ex.getCause() instanceof BusinessException,
                    "cause 应为 BusinessException，实际：" + ex.getCause());
            assertTrue(ex.getCause().getMessage() != null
                            && ex.getCause().getMessage().contains("所选分类不存在"),
                    "异常信息应含「所选分类不存在」，实际：" + ex.getCause().getMessage());
            assertEquals(0, intOf("SELECT COUNT(*) FROM book WHERE isbn = '9787999900003'").intValue(),
                    "分类已删后不应插入图书");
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
    @DisplayName("删除后新增/导入引用会被拒：已删分类的 add 抛「所选分类不存在」，importBooks 行级失败且不落库")
    void deletedCategory_rejectedByAddAndImport() {
        jdbc.update("INSERT INTO category (name) VALUES ('已删测试分类Y')");
        Long categoryId = jdbc.queryForObject(
                "SELECT id FROM category WHERE name = '已删测试分类Y'", Long.class);
        assertNotNull(categoryId, "应创建测试分类");
        categoryService.delete(categoryId);
        assertEquals(1, intOf("SELECT deleted FROM category WHERE id = ?", categoryId).intValue(),
                "分类应已被逻辑删除");

        BookDTO dto = newBookDto("9787999900004", categoryId, 1L);
        BusinessException e = assertThrows(BusinessException.class, () -> bookService.add(dto));
        assertTrue(e.getMessage() != null && e.getMessage().contains("所选分类不存在"),
                "异常信息应含「所选分类不存在」，实际：" + e.getMessage());
        assertEquals(0, intOf("SELECT COUNT(*) FROM book WHERE isbn = '9787999900004'").intValue(),
                "引用已删分类的新增不应落库");

        String publisherName = jdbc.queryForObject(
                "SELECT name FROM publisher WHERE id = 1", String.class);
        BookImportRow row = new BookImportRow();
        row.setIsbn("9787999900005");
        row.setTitle("导入测试图书");
        row.setAuthor("测试作者");
        row.setCategoryName("已删测试分类Y");
        row.setPublisherName(publisherName);
        row.setTotalStock(1);
        row.setStock(1);
        BookImportResultVO result = bookService.importBooks(List.of(row));
        assertEquals(1, result.getTotal(), "导入总行数应为 1");
        assertEquals(0, result.getSuccess(), "引用已删分类的导入行不应成功");
        assertEquals(1, result.getFailed(), "引用已删分类的导入行应计失败");
        assertTrue(result.getErrors().stream().anyMatch(s -> s.contains("分类不存在")),
                "导入错误明细应含「分类不存在」，实际：" + result.getErrors());
        assertEquals(0, intOf("SELECT COUNT(*) FROM book WHERE isbn = '9787999900005'").intValue(),
                "引用已删分类的导入不应落库");
    }

    @Test
    @DisplayName("元数据守卫：分类/出版社删除与图书 add/update/importBooks 均为 READ COMMITTED，Mapper 锁 SQL 含 FOR UPDATE")
    void catalogWriteFlowsUseReadCommittedAndLockSql() throws Exception {
        assertReadCommitted(CategoryServiceImpl.class, "delete", Long.class);
        assertReadCommitted(PublisherServiceImpl.class, "delete", Long.class);
        assertReadCommitted(BookServiceImpl.class, "add", BookDTO.class);
        assertReadCommitted(BookServiceImpl.class, "update", Long.class, BookDTO.class);
        assertReadCommitted(BookServiceImpl.class, "importBooks", List.class);

        for (String method : new String[]{"lockByIdForUpdate", "lockAllForUpdate"}) {
            if ("lockByIdForUpdate".equals(method)) {
                Select c = CategoryMapper.class.getMethod(method, Long.class).getAnnotation(Select.class);
                Select p = PublisherMapper.class.getMethod(method, Long.class).getAnnotation(Select.class);
                assertNotNull(c, "CategoryMapper." + method + " 应有 @Select");
                assertNotNull(p, "PublisherMapper." + method + " 应有 @Select");
                assertTrue(String.join(" ", c.value()).toUpperCase().contains("FOR UPDATE"),
                        "CategoryMapper." + method + " 应含 FOR UPDATE：" + String.join(" ", c.value()));
                assertTrue(String.join(" ", p.value()).toUpperCase().contains("FOR UPDATE"),
                        "PublisherMapper." + method + " 应含 FOR UPDATE：" + String.join(" ", p.value()));
            } else {
                Select c = CategoryMapper.class.getMethod(method).getAnnotation(Select.class);
                Select p = PublisherMapper.class.getMethod(method).getAnnotation(Select.class);
                assertNotNull(c, "CategoryMapper." + method + " 应有 @Select");
                assertNotNull(p, "PublisherMapper." + method + " 应有 @Select");
                String csql = String.join(" ", c.value()).toUpperCase();
                String psql = String.join(" ", p.value()).toUpperCase();
                assertTrue(csql.contains("FOR UPDATE") && csql.contains("ORDER BY ID"),
                        "CategoryMapper." + method + " 应含 FOR UPDATE 与 ORDER BY ID：" + csql);
                assertTrue(psql.contains("FOR UPDATE") && psql.contains("ORDER BY ID"),
                        "PublisherMapper." + method + " 应含 FOR UPDATE 与 ORDER BY ID：" + psql);
            }
        }
    }

    private static void assertReadCommitted(Class<?> type, String method, Class<?>... params) throws Exception {
        Transactional tx = type.getMethod(method, params).getAnnotation(Transactional.class);
        assertNotNull(tx, type.getSimpleName() + "." + method + " 应有 @Transactional");
        assertEquals(Isolation.READ_COMMITTED, tx.isolation(),
                type.getSimpleName() + "." + method + " 应为 READ COMMITTED");
    }
}
