package com.library.audit.rules;

import com.library.audit.AuditRule;
import com.library.config.RuleProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 巡检规则有序注册表（唯一登记处）。
 *
 * 输出顺序 = 本表登记顺序（BorrowRuleProvider R1–R5 → FineRuleProvider R6–R9b → SoftDeleteRuleProvider R10a–R10d）；
 * 新增规则族 = 新建 Provider 并在此登记一行；{@link com.library.audit.AuditRules} 只保留门面 API。
 */
public final class AuditRuleRegistry {

    /** 有序 Provider 列表（登记顺序决定规则输出顺序） */
    private static final List<AuditRuleProvider> PROVIDERS = List.of(
            new BorrowRuleProvider(),
            new FineRuleProvider(),
            new SoftDeleteRuleProvider()
    );

    private AuditRuleRegistry() {
    }

    /** 聚合全部 Provider 的规则（保持登记顺序，返回不可变列表） */
    public static List<AuditRule> buildAll(RuleProperties properties) {
        List<AuditRule> rules = new ArrayList<>(14);
        for (AuditRuleProvider provider : PROVIDERS) {
            rules.addAll(provider.rules(properties));
        }
        return List.copyOf(rules);
    }
}
