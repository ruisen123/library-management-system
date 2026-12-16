package com.library.audit;

import com.library.audit.rules.AuditRuleRegistry;
import com.library.config.RuleProperties;

import java.util.List;

/**
 * 巡检规则门面（唯一事实源入口）
 *
 * 口径（《规则清单唯一口径表》v1.0）：
 *   - 10 条规则（R1–R10），展开 14 项检查（R9、R10 为"族"规则）
 *   - 判定 SQL 为唯一事实源；定位 SQL 仅用于异常可读标识
 *   - 修改任何 SQL 必须同步重跑「等价性验证」与「万级性能实测」
 *
 * 结构：规则定义已按规则族拆到 {@code com.library.audit.rules} 下的 Provider
 * （BorrowRuleProvider R1–R5 / FineRuleProvider R6–R9b / SoftDeleteRuleProvider R10a–R10d），
 * 由 {@link AuditRuleRegistry} 有序注册；本类只保留门面/刷新/计数/查找，公开静态 API 不变。
 *
 * 数值规则：R8 的罚金单价来自 {@link RuleProperties#getFinePerDay()}（libms.rules.fine-per-day），
 * 期望值文案与判定/定位 SQL 共用同一个值（由 FineRuleProvider 生成）；Spring 启动时由 {@link AuditRulesBinder} 绑定配置。
 *
 * 删除可见性：每条规则自行声明是否包含已逻辑删除数据（自定义 SQL 不经 @TableLogic 改写）；
 * 对侧引用条件显式限定，避免把"合法历史"误判为异常。
 */
public final class AuditRules {

    private AuditRules() {
    }

    /**
     * 当前生效的规则表（14 项）。
     * 未绑定 Spring 配置（如纯单测）时使用与 application.yml 相同的默认值构建；
     * Spring 启动时由 {@link #refresh(RuleProperties)} 按 libms.rules.* 刷新。
     */
    public static volatile List<AuditRule> ALL = build(new RuleProperties());

    /** 检查项条数（可执行粒度，14） */
    public static volatile int CHECK_COUNT = ALL.size();

    /** 规则条数（R1–R10 共 10 条；R9、R10 为族规则，由多个检查项展开） */
    public static volatile int RULE_COUNT = ruleCount(ALL);

    /**
     * 按给定规则配置构建规则表（R1–R10，共 14 项检查）。
     * 聚合注册表中各 Provider 的规则（保持 R1…R10d 顺序）；rules 为 null 时按默认配置构建。
     * R8 的期望值文案与两条 SQL 里的罚金单价由 rules.finePerDay 生成，避免多源数字漂移。
     */
    public static List<AuditRule> build(RuleProperties rules) {
        return AuditRuleRegistry.buildAll(rules == null ? new RuleProperties() : rules);
    }

    /** 按给定配置刷新生效规则表（Spring 启动时由 {@link AuditRulesBinder} 调用） */
    public static void refresh(RuleProperties rules) {
        List<AuditRule> rebuilt = build(rules);
        ALL = rebuilt;
        CHECK_COUNT = rebuilt.size();
        RULE_COUNT = ruleCount(rebuilt);
    }

    private static int ruleCount(List<AuditRule> rules) {
        return (int) rules.stream()
                .map(r -> r.getId().replaceAll("[a-z]$", ""))
                .distinct()
                .count();
    }

    /** 按编号取规则；不存在返回 null */
    public static AuditRule byId(String id) {
        if (id == null) {
            return null;
        }
        for (AuditRule rule : ALL) {
            if (rule.getId().equals(id)) {
                return rule;
            }
        }
        return null;
    }
}
