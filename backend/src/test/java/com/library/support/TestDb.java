package com.library.support;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/**
 * JUnit 集成测试的独立测试库（默认 library_db_junit）。
 *
 * reset() 每次用 docs/04 种子脚本重建全部表（脚本自身先 DROP TABLE 再 CREATE TABLE + INSERT），
 * 不 DROP 数据库本身——连接池里的连接仍然有效；也不会触碰 library_db。
 * 连接参数可用 LIBMS_JUNIT_DB_HOST/PORT/USER/PWD/NAME 环境变量覆盖。
 */
public final class TestDb {

    public static final String HOST = env("LIBMS_JUNIT_DB_HOST", "localhost");
    public static final String PORT = env("LIBMS_JUNIT_DB_PORT", "3306");
    public static final String NAME = env("LIBMS_JUNIT_DB", "library_db_junit");
    public static final String USER = env("LIBMS_JUNIT_DB_USER", "root");
    public static final String PWD = env("LIBMS_JUNIT_DB_PWD", "123456");

    private TestDb() {
    }

    private static String env(String key, String fallback) {
        String v = System.getenv(key);
        return (v == null || v.isBlank()) ? fallback : v.trim();
    }

    /** 建库（若不存在）并用 docs/04 重置种子数据；任何一步失败都抛出带排查指引的异常。 */
    public static void reset() {
        String url = "jdbc:mysql://" + HOST + ":" + PORT + "/?useUnicode=true&characterEncoding=utf8"
                + "&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true";
        try (Connection conn = DriverManager.getConnection(url, USER, PWD)) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE DATABASE IF NOT EXISTS `" + NAME
                        + "` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci");
                st.execute("USE `" + NAME + "`");
            }
            String sql = Files.readString(seedSql(), StandardCharsets.UTF_8).replace("library_db", NAME);
            ScriptUtils.executeSqlScript(conn,
                    new EncodedResource(new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8)),
                            StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(
                    "JUnit 集成测试需要可用的 MySQL（" + HOST + ":" + PORT + "，测试库 " + NAME
                            + "，口令来自 LIBMS_JUNIT_DB_PWD，默认 123456）。请先启动本机 MySQL 后重试；"
                            + "只跑纯逻辑单测可用 mvn test -Dtest='!*IntegrationTest'。原因：" + e.getMessage(), e);
        }
    }

    private static Path seedSql() {
        Path fromBackend = Path.of("..", "docs", "04_数据库设计.sql").toAbsolutePath().normalize();
        if (Files.isRegularFile(fromBackend)) {
            return fromBackend;
        }
        Path fromRoot = Path.of("docs", "04_数据库设计.sql").toAbsolutePath().normalize();
        if (Files.isRegularFile(fromRoot)) {
            return fromRoot;
        }
        throw new IllegalStateException("找不到种子脚本 docs/04_数据库设计.sql（cwd="
                + Path.of("").toAbsolutePath() + "）");
    }
}
