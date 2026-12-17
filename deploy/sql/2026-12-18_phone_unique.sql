-- ============================================================
-- LibMS 手机号唯一索引补丁（2026-12-18）
-- 适用：已有 library_db（新库直接执行 docs/04_数据库设计.sql 即可，已含本索引）
-- 作用：为 sys_user.phone 增加生成列 uk_phone 与唯一索引 uk_sys_user_phone，
--       仅未删除且非 NULL 的行参与唯一约束（逻辑删除后自动释放、NULL 可重复）。
-- 特性：可重复执行；列/索引已存在则跳过。
-- 顺序：先查重（存在重复手机号则报错中止，不创建列/索引）→ 规范化存量（空白串归一 NULL、
--       去首尾空白）→ 建生成列 → 建唯一索引。
-- 注意：MySQL 的 DDL 会自动提交，无法整体回滚；故查重必须在任何 UPDATE/DDL 之前执行。
-- 使用前请备份；执行：
--   mysql -u root -p --default-character-set=utf8mb4 library_db < deploy/sql/2026-12-18_phone_unique.sql
-- ============================================================
SET NAMES utf8mb4;

USE `library_db`;

DROP PROCEDURE IF EXISTS `libms_apply_phone_unique`;
DELIMITER $$
CREATE PROCEDURE `libms_apply_phone_unique`()
BEGIN
    DECLARE dup_count INT DEFAULT 0;
    DECLARE dup_sample VARCHAR(128) DEFAULT NULL;

    -- a. 查重：未删除且非空白的手机号，按 TRIM 后分组，存在重复则直接报错中止
    SELECT COUNT(*) INTO dup_count FROM (
        SELECT TRIM(`phone`) AS `p`
        FROM `sys_user`
        WHERE `deleted` = 0 AND `phone` IS NOT NULL AND TRIM(`phone`) <> ''
        GROUP BY TRIM(`phone`)
        HAVING COUNT(*) > 1
    ) t;
    IF dup_count > 0 THEN
        SELECT TRIM(`phone`) INTO dup_sample FROM (
            SELECT TRIM(`phone`) AS `phone`
            FROM `sys_user`
            WHERE `deleted` = 0 AND `phone` IS NOT NULL AND TRIM(`phone`) <> ''
            GROUP BY TRIM(`phone`)
            HAVING COUNT(*) > 1
            ORDER BY TRIM(`phone`)
            LIMIT 1
        ) d;
        SET @dup_msg = CONCAT('存在重复手机号，请先人工处理后再执行（重复值示例：', dup_sample, '）');
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = @dup_msg;
    END IF;

    -- b. 规范化存量（查重通过后执行，避免制造新冲突）：
    --    空白串归一为 NULL；非空值去首尾空白（用二进制比较，避免 PAD SPACE 排序规则忽略尾部空格）
    UPDATE `sys_user`
       SET `phone` = NULL
     WHERE `phone` IS NOT NULL AND TRIM(`phone`) = '';

    UPDATE `sys_user`
       SET `phone` = TRIM(`phone`)
     WHERE `phone` IS NOT NULL
       AND CAST(`phone` AS BINARY) <> CAST(TRIM(`phone`) AS BINARY);

    -- c. 生成列 uk_phone（若不存在）：仅未删除且非 NULL 的手机号参与唯一
    IF (SELECT COUNT(*) FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user'
          AND COLUMN_NAME = 'uk_phone') = 0 THEN
        ALTER TABLE `sys_user`
            ADD COLUMN `uk_phone` VARCHAR(20)
            GENERATED ALWAYS AS (IF(`deleted` = 0, `phone`, NULL)) STORED;
    END IF;

    -- d. 唯一索引 uk_sys_user_phone（若不存在）
    IF (SELECT COUNT(*) FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user'
          AND INDEX_NAME = 'uk_sys_user_phone') = 0 THEN
        CREATE UNIQUE INDEX `uk_sys_user_phone` ON `sys_user` (`uk_phone`);
    END IF;
END$$
DELIMITER ;

CALL `libms_apply_phone_unique`();
DROP PROCEDURE IF EXISTS `libms_apply_phone_unique`;
