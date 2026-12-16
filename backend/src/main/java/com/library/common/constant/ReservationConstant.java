package com.library.common.constant;

/**
 * 预约业务常量
 *
 * 预约取书保留天数已收敛到 application.yml 的 libms.rules.ready-hold-days（见 config.RuleProperties）。
 */
public interface ReservationConstant {
    /** 单个读者同时有效的预约上限（排队中 + 待取书） */
    int MAX_ACTIVE_PER_USER = 5;
}
