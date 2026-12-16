package com.library.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 业务规则配置（libms.rules.*）
 *
 * 把最常被改的 5 个规则收敛到 application.yml：借期、续借延长天数、默认可借上限、
 * 逾期日罚金单价、预约取书保留天数。默认值与改造前的 Java 常量一致；
 * 巡检 R8 的文案与判定/定位 SQL 也从这里取值（同一份 finePerDay，不再两处写死）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "libms.rules")
public class RuleProperties {

    /** 借期（天） */
    private int borrowDays = 30;
    /** 续借延长天数 */
    private int renewDays = 30;
    /** 读者未单独设置 borrow_limit 时的默认可借上限（册） */
    private int maxBorrow = 5;
    /** 逾期罚金单价（元/天） */
    private double finePerDay = 0.5;
    /** 预约到书后保留天数（逾期未取则顺延给下一位） */
    private int readyHoldDays = 7;
}
