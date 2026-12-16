package com.library.common.constant;

/**
 * 罚金类型与缴纳状态常量（对应 fine_record）
 *
 * 业务规则（借期 / 续借 / 默认可借上限 / 日罚金单价 / 预约取书保留天数）已收敛到
 * application.yml 的 libms.rules.*（见 config.RuleProperties），不写在本接口。
 */
public interface FineConstant {

    // 罚金类型
    Integer TYPE_OVERDUE = 1;  // 逾期罚金
    Integer TYPE_DAMAGE = 2;   // 破损赔偿
    Integer TYPE_LOST = 3;     // 遗失赔偿

    // 缴纳状态
    Integer STATUS_UNPAID = 1; // 未缴
    Integer STATUS_PAID = 2;   // 已缴
}
