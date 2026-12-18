-- ============================================================
-- LibMS 借阅统计索引补丁（2026-12-19）
-- 适用：已有 library_db（新库直接执行 docs/04_数据库设计.sql 即可，已含生成列与索引）
-- 作用：
--   ① borrow_record 增加生成列 borrow_month（CHAR(7) STORED，= LEFT(borrow_date, 7)），
--      供近 12 个月借阅趋势按月份聚合走索引，语义等价于原 DATE_FORMAT(borrow_date, '%Y-%m')；
--   ② 新增复合索引 idx_borrow_status_return (status, return_date)，
--      总览在借计数（status=?）与今日归还计数（status=? AND return_date=?）由全表/全索引扫描变 ref/范围；
--   ③ 新增索引 idx_borrow_month (borrow_month)，趋势查询走范围索引。
-- 特性：可重复执行；列/索引已存在则跳过。
-- 注意：
--   · 在已有大表上 ADD COLUMN ... STORED 会回填并重建表，耗时与行数成正比，且可能阻塞写入；
--   · CREATE INDEX 为在线 DDL，但仍会占用 I/O 并影响写入，数据量大时应评估执行窗口；
--   · MySQL 的 DDL 会自动提交，无法整体回滚；建议先备份、在业务低峰期执行。
-- 执行：
--   mysql -u root -p --default-character-set=utf8mb4 library_db < deploy/sql/2026-12-19_borrow_stats_indexes.sql
-- ============================================================
SET NAMES utf8mb4;

USE `library_db`;

DROP PROCEDURE IF EXISTS `libms_apply_borrow_stats_indexes`;
DELIMITER $$
CREATE PROCEDURE `libms_apply_borrow_stats_indexes`()
BEGIN
    -- a. 生成列 borrow_month（若不存在）：借出月份 YYYY-MM，预先计算供索引使用
    IF (SELECT COUNT(*) FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'borrow_record'
          AND COLUMN_NAME = 'borrow_month') = 0 THEN
        ALTER TABLE `borrow_record`
            ADD COLUMN `borrow_month` CHAR(7)
            GENERATED ALWAYS AS (LEFT(`borrow_date`, 7)) STORED
            COMMENT '借出月份（YYYY-MM）；供近 12 个月趋势聚合走索引';
    END IF;

    -- b. 复合索引 idx_borrow_status_return（若不存在）：在借计数与今日归还计数
    IF (SELECT COUNT(*) FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'borrow_record'
          AND INDEX_NAME = 'idx_borrow_status_return') = 0 THEN
        CREATE INDEX `idx_borrow_status_return` ON `borrow_record` (`status`, `return_date`);
    END IF;

    -- c. 索引 idx_borrow_month（若不存在）：近 12 个月借阅趋势按月聚合
    IF (SELECT COUNT(*) FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'borrow_record'
          AND INDEX_NAME = 'idx_borrow_month') = 0 THEN
        CREATE INDEX `idx_borrow_month` ON `borrow_record` (`borrow_month`);
    END IF;
END$$
DELIMITER ;

CALL `libms_apply_borrow_stats_indexes`();
DROP PROCEDURE IF EXISTS `libms_apply_borrow_stats_indexes`;
