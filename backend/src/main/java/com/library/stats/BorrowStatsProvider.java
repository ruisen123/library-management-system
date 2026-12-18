package com.library.stats;

import java.time.LocalDate;
import java.util.Map;

/**
 * 借阅统计读侧抽象：以进程内写穿计数替代热路径上的 O(N) 统计/计数 SQL
 * （总览 onBorrow/todayBorrow/todayReturn、近 12 个月趋势、借阅记录无筛选分页 total）。
 *
 * 单实例假设（与登录黑名单/注册限流同口径）：进程重启后从 DB 重建；多实例不支持。
 * 外部直接 SQL 修改 borrow_record 后最迟一个对账周期（默认 30s）生效。
 */
public interface BorrowStatsProvider {

    /** 当前业务日期（与 tracker 的 Clock 同源；供趋势窗口等 Java 侧日期计算） */
    LocalDate today();

    /** borrow_record 总行数（无筛选分页的总条数） */
    long totalRecords();

    /** 今日借出数（borrow_date = 今日） */
    long todayBorrow();

    /** 今日归还数（status = 2 且 return_date = 今日） */
    long todayReturn();

    /** 当前在借数（status = 1） */
    long onBorrow();

    /** 指定状态的记录数（status ∈ {1,2,3}，其余返回 0） */
    long statusCount(int status);

    /** 各月借出量快照：key 为 "YYYY-MM"（借出月份），value 为该月借出记录数 */
    Map<String, Long> monthlyBorrowCounts();
}
