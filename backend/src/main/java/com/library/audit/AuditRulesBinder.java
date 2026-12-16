package com.library.audit;

import com.library.config.RuleProperties;
import org.springframework.stereotype.Component;

/**
 * 启动时把 libms.rules 配置绑定到巡检规则表：
 * R8 的期望值文案与判定/定位 SQL 由同一份 finePerDay 生成（不再写死单价）。
 */
@Component
public class AuditRulesBinder {

    public AuditRulesBinder(RuleProperties ruleProperties) {
        AuditRules.refresh(ruleProperties);
    }
}
