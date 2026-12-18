package com.library.service;

import com.library.common.exception.BusinessException;
import com.library.dto.UserDTO;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * sys_user.phone 生成列唯一索引（真实 MySQL 测试库）：
 * 1) 数据库层兜底：未删除且同手机号的第二条写入被 uk_sys_user_phone 拒绝；
 * 2) 逻辑删除后生成列变 NULL，释放手机号可被新账号复用；
 * 3) NULL 不参与唯一约束（可多行并存）；
 * 4) 服务层“先查后插”的友好提示保持不变；
 * 5) 并发新增同一手机号由数据库唯一索引兜底，恰好 1 条成功。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("sys_user.phone 生成列唯一索引（真实 MySQL 测试库）")
class PhoneUniqueIndexIntegrationTest {

    private static final String INSERT_USER_SQL =
            "INSERT INTO sys_user (username, password, real_name, role, gender, phone) "
                    + "VALUES (?, 'x', '手机号探针', 'READER', 0, ?)";
    private static final String INSERT_NULL_PHONE_SQL =
            "INSERT INTO sys_user (username, password, real_name, role, gender, phone) "
                    + "VALUES (?, 'x', '手机号探针', 'READER', 0, NULL)";

    @Autowired
    private UserService userService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @BeforeEach
    void resetDb() {
        TestDb.reset();
        UserContext.clear();
    }

    @AfterEach
    void clearUserContext() {
        UserContext.clear();
    }

    private static UserDTO reader(String username, String phone) {
        UserDTO dto = new UserDTO();
        dto.setUsername(username);
        dto.setPassword("abc12345");
        dto.setRealName("手机号测试读者");
        dto.setRole("READER");
        dto.setGender(1);
        dto.setPhone(phone);
        return dto;
    }

    private static String messageChain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        Throwable cur = t;
        while (cur != null) {
            if (cur.getMessage() != null) {
                sb.append(cur.getMessage()).append(" | ");
            }
            cur = cur.getCause();
        }
        return sb.toString();
    }

    private static Path phoneUniqueMigrationSql() {
        Path fromBackend = Path.of("..", "deploy", "sql", "2026-12-18_phone_unique.sql").toAbsolutePath().normalize();
        if (Files.isRegularFile(fromBackend)) {
            return fromBackend;
        }
        Path fromRoot = Path.of("deploy", "sql", "2026-12-18_phone_unique.sql").toAbsolutePath().normalize();
        if (Files.isRegularFile(fromRoot)) {
            return fromRoot;
        }
        throw new IllegalStateException("找不到迁移脚本 deploy/sql/2026-12-18_phone_unique.sql（cwd="
                + Path.of("").toAbsolutePath() + "）");
    }

    /**
     * 在当前测试库上执行迁移脚本 deploy/sql/2026-12-18_phone_unique.sql：
     * 跳过脚本的 USE library_db（JDBC 连接已在测试库上），去掉 DELIMITER 指令后建存储过程并 CALL。
     */
    private void runPhoneUniqueMigrationScript() throws Exception {
        String sql = Files.readString(phoneUniqueMigrationSql(), StandardCharsets.UTF_8);
        int procStart = sql.indexOf("CREATE PROCEDURE `libms_apply_phone_unique`()");
        int procEnd = sql.indexOf("END$$", procStart);
        if (procStart < 0 || procEnd < 0) {
            throw new IllegalStateException("迁移脚本结构变化：找不到 libms_apply_phone_unique 存储过程体");
        }
        String createProc = sql.substring(procStart, procEnd) + "END";
        try (Connection conn = dataSource.getConnection(); Statement st = conn.createStatement()) {
            st.execute("DROP PROCEDURE IF EXISTS `libms_apply_phone_unique`");
            st.execute(createProc);
            try {
                st.execute("CALL `libms_apply_phone_unique`()");
            } finally {
                st.execute("DROP PROCEDURE IF EXISTS `libms_apply_phone_unique`");
            }
        }
    }

    private int activeCountByPhone(String phone) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE deleted = 0 AND phone = ?", Integer.class, phone);
        return n == null ? 0 : n;
    }

    private int countByUsername(String username) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username = ? AND deleted = 0", Integer.class, username);
        return n == null ? 0 : n;
    }

    @Test
    @DisplayName("数据库层兜底：同手机号的未删除行第二条写入被 uk_sys_user_phone 拒绝")
    void dbUniqueIndexRejectsDuplicateActivePhone() {
        // 与种子 reader001（id=3）重复的手机号：换一个未使用的登录名直接写入，绕过服务层校验
        DataIntegrityViolationException seedDup = assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update(INSERT_USER_SQL, "phone_dup_seed", "13800000003"));
        assertTrue(messageChain(seedDup).contains("uk_sys_user_phone"),
                "异常应指向唯一索引 uk_sys_user_phone，实际：" + messageChain(seedDup));
        assertEquals(1, activeCountByPhone("13800000003"), "未删除且同手机号的行应仍只有 1 条");

        // 全新手机号：第一条成功，第二条被同一唯一索引拒绝
        jdbc.update(INSERT_USER_SQL, "phone_dup_a", "13800001111");
        DataIntegrityViolationException dup = assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update(INSERT_USER_SQL, "phone_dup_b", "13800001111"));
        assertTrue(messageChain(dup).contains("uk_sys_user_phone"),
                "异常应指向唯一索引 uk_sys_user_phone，实际：" + messageChain(dup));
        assertEquals(1, activeCountByPhone("13800001111"), "未删除且同手机号的行应仍只有 1 条");
        assertEquals(0, countByUsername("phone_dup_b"), "被拒绝的插入不应留下记录");
    }

    @Test
    @DisplayName("逻辑删除后释放：已删除用户的手机号可被新账号复用")
    void logicalDeleteReleasesPhone() {
        assertEquals(1, activeCountByPhone("13800000003"), "前置：种子 reader001 占用手机号 13800000003");
        jdbc.update("UPDATE sys_user SET deleted = 1 WHERE id = 3");

        jdbc.update(INSERT_USER_SQL, "phone_reuse_reader", "13800000003");

        assertEquals(1, activeCountByPhone("13800000003"), "复用后未删除且同手机号的行应只有新账号 1 条");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username = 'phone_reuse_reader' AND deleted = 0 AND phone = '13800000003'",
                Integer.class).intValue(), "新账号应处于有效状态");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE id = 3 AND deleted = 1",
                Integer.class).intValue(), "原用户应保持逻辑删除");
    }

    @Test
    @DisplayName("NULL 不参与唯一约束：多条未删除且手机号为 NULL 的用户可并存")
    void nullPhonesDoNotParticipateInUnique() {
        jdbc.update(INSERT_NULL_PHONE_SQL, "phone_null_a");
        jdbc.update(INSERT_NULL_PHONE_SQL, "phone_null_b");

        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username IN ('phone_null_a', 'phone_null_b') AND phone IS NULL AND deleted = 0",
                Integer.class).intValue(), "两条 NULL 手机号用户都应写入成功");
    }

    @Test
    @DisplayName("服务层行为不变：重复手机号仍先由应用层返回友好业务提示")
    void serviceLayerStillReturnsFriendlyDuplicateMessage() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> userService.add(reader("svc_phone_dup", "13800000003")));
        assertTrue(e.getMessage() != null && e.getMessage().contains("手机号"),
                "应返回包含“手机号”的业务提示，实际：" + e.getMessage());
        assertEquals(0, countByUsername("svc_phone_dup"), "应用层拦截后不应写入新用户");
        assertEquals(1, activeCountByPhone("13800000003"), "库内手机号占用情况不变");
    }

    @Test
    @DisplayName("服务层新增合法手机号：正常写入并可通过数据库唯一索引")
    void serviceAddWithNewPhoneSucceeds() {
        userService.add(reader("svc_phone_new", "13912345678"));

        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username = 'svc_phone_new' AND deleted = 0 AND phone = '13912345678'",
                Integer.class).intValue(), "合法新手机号应新增成功");
    }

    @Test
    @DisplayName("并发新增同一手机号：数据库唯一索引兜底，恰好 1 条成功")
    void concurrentAddSamePhone_onlyOneSucceeds() throws Exception {
        int threads = 2;
        String phone = "13900009999";
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<Throwable>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                final String username = "concurrent_phone_" + i;
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    try {
                        userService.add(reader(username, phone));
                        return null;
                    } catch (Throwable t) {
                        return t;
                    }
                }));
            }
            int success = 0;
            int failure = 0;
            for (Future<Throwable> f : futures) {
                Throwable t = f.get(30, TimeUnit.SECONDS);
                if (t == null) {
                    success++;
                } else {
                    failure++;
                    assertTrue(t instanceof BusinessException || t instanceof DataIntegrityViolationException,
                            "失败方应为应用层查重或数据库唯一索引拒绝，实际：" + t);
                }
            }
            assertEquals(1, success, "并发新增同一手机号应恰好 1 条成功");
            assertEquals(1, failure, "并发新增同一手机号应有 1 条失败");
            assertEquals(1, activeCountByPhone(phone), "库内未删除且同手机号的行应只有 1 条");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("迁移脚本规范化：空白手机号归一 NULL、首尾空白去空格，重复执行幂等")
    void migrationScript_normalizesBlankAndTrimmedPhones() throws Exception {
        // 模拟迁移前的存量脏数据：全空白手机号与前后带空白的合法手机号（互不冲突，可直接写入）
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, gender, phone) "
                + "VALUES ('legacy_blank_phone', 'x', '存量空白手机号', 'READER', 0, '   ')");
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, gender, phone) "
                + "VALUES ('legacy_trim_phone', 'x', '存量带空白手机号', 'READER', 0, ' 13911112222 ')");

        runPhoneUniqueMigrationScript();

        assertNull(jdbc.queryForObject(
                        "SELECT phone FROM sys_user WHERE username = 'legacy_blank_phone' AND deleted = 0", String.class),
                "空白手机号应被迁移脚本归一为 NULL（不参与唯一约束）");
        assertEquals("13911112222", jdbc.queryForObject(
                        "SELECT phone FROM sys_user WHERE username = 'legacy_trim_phone' AND deleted = 0", String.class),
                "带首尾空白的手机号应被去空白");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'uk_phone'", Integer.class).intValue(),
                "生成列 uk_phone 应存在且唯一");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = 'sys_user' AND INDEX_NAME = 'uk_sys_user_phone'", Integer.class).intValue(),
                "唯一索引 uk_sys_user_phone 应存在且唯一");

        // 幂等：再执行一次不报错、结果不变
        runPhoneUniqueMigrationScript();
        assertNull(jdbc.queryForObject(
                "SELECT phone FROM sys_user WHERE username = 'legacy_blank_phone' AND deleted = 0", String.class));
        assertEquals("13911112222", jdbc.queryForObject(
                "SELECT phone FROM sys_user WHERE username = 'legacy_trim_phone' AND deleted = 0", String.class));
    }

    @Test
    @DisplayName("迁移脚本查重：去空白后与现有手机号重复时中止，且不改动任何存量")
    void migrationScript_abortsWhenTrimmedPhoneDuplicates() {
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, gender, phone) "
                + "VALUES ('legacy_trim_dup', 'x', '去空白后重复', 'READER', 0, ' 13911112222 ')");
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, gender, phone) "
                + "VALUES ('legacy_plain', 'x', '已存在手机号', 'READER', 0, '13911112222')");

        Exception ex = assertThrows(Exception.class, this::runPhoneUniqueMigrationScript);
        assertTrue(messageChain(ex).contains("存在重复手机号"),
                "应按 TRIM 后查重并 SIGNAL 中止，实际：" + messageChain(ex));
        // 查重在规范化之前执行：两行原样保留（带前导空格的那行未被去空白）
        assertEquals(" 13911112222 ", jdbc.queryForObject(
                "SELECT phone FROM sys_user WHERE username = 'legacy_trim_dup' AND deleted = 0", String.class));
        assertEquals("13911112222", jdbc.queryForObject(
                "SELECT phone FROM sys_user WHERE username = 'legacy_plain' AND deleted = 0", String.class));
    }
}
