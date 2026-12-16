package com.library.audit.rules;

import com.library.audit.AuditRule;
import com.library.config.RuleProperties;

import java.util.List;

/**
 * 巡检规则 Provider：按规则族声明各自的检查项。
 *
 * 新增规则 = 新增/修改一个 Provider，并在 {@link AuditRuleRegistry} 登记（登记顺序即输出顺序）；
 * 规则字段内容（编号、名称、层级、严重度、范围、期望值、排除说明、判定/定位 SQL）仍以口径表为唯一事实源。
 */
public interface AuditRuleProvider {

    /**
     * 返回本 Provider 负责的检查项（列表顺序即规则输出顺序）。
     * R8 等随配置变化的规则从传入的 {@link RuleProperties} 取值，保证业务与巡检同源。
     */
    List<AuditRule> rules(RuleProperties properties);
}
