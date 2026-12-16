package com.library.config;

import com.library.audit.AuditRule;
import com.library.audit.AuditRules;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 业务规则配置纯逻辑测试（不依赖 Spring / 数据库）：
 * 默认值必须与改造前常量一致，且巡检 R8 的文案与两条 SQL 与 finePerDay 同源。
 */
@DisplayName("RuleProperties：业务规则配置默认值与巡检 R8 同源")
class RulePropertiesTest {

    private static AuditRule byId(List<AuditRule> rules, String id) {
        return rules.stream().filter(r -> id.equals(r.getId())).findFirst().orElse(null);
    }

    @Test
    @DisplayName("默认值与改造前一致：借期 30 / 续借 30 / 默认额度 5 / 日罚金 0.5 / 预约保留 7")
    void defaults_matchLegacyRuleValues() {
        RuleProperties rules = new RuleProperties();

        assertEquals(30, rules.getBorrowDays());
        assertEquals(30, rules.getRenewDays());
        assertEquals(5, rules.getMaxBorrow());
        assertEquals(0.5, rules.getFinePerDay());
        assertEquals(7, rules.getReadyHoldDays());
    }

    @Test
    @DisplayName("默认配置构建的 R8 文案与两条 SQL 与改造前逐字一致（0.5 元/天）")
    void defaultBuild_keepsR8TextAndSqlUnchanged() {
        AuditRule r8 = byId(AuditRules.build(new RuleProperties()), "R8");
        assertNotNull(r8);

        assertEquals("金额 = 逾期天数 × 0.5 元（逾期天数=归还日期-应还日期）", r8.getExpected());
        assertEquals("SELECT COUNT(*) FROM fine_record f JOIN borrow_record br ON br.id=f.borrow_id WHERE f.type=1 AND br.return_date IS NOT NULL AND f.amount<>ROUND(DATEDIFF(br.return_date,br.due_date)*0.5,2);",
                r8.getCountSql());
        assertEquals("SELECT CONCAT('fineId=', f.id) FROM fine_record f JOIN borrow_record br ON br.id=f.borrow_id WHERE f.type=1 AND br.return_date IS NOT NULL AND f.amount<>ROUND(DATEDIFF(br.return_date,br.due_date)*0.5,2) LIMIT 5",
                r8.getLocationSql());
    }

    @Test
    @DisplayName("改 finePerDay=1.0 后：R8 文案与两条 SQL 同源变为 1.0，无 0.5 残留，其余规则不受影响")
    void build_r8FollowsConfiguredFinePerDay() {
        RuleProperties rules = new RuleProperties();
        rules.setFinePerDay(1.0);

        List<AuditRule> configured = AuditRules.build(rules);
        AuditRule r8 = byId(configured, "R8");
        assertNotNull(r8);

        assertEquals("金额 = 逾期天数 × 1.0 元（逾期天数=归还日期-应还日期）", r8.getExpected());
        assertTrue(r8.getCountSql().contains("ROUND(DATEDIFF(br.return_date,br.due_date)*1.0,2)"), r8.getCountSql());
        assertTrue(r8.getLocationSql().contains("ROUND(DATEDIFF(br.return_date,br.due_date)*1.0,2)"), r8.getLocationSql());
        assertFalse(r8.getExpected().contains("0.5"));
        assertFalse(r8.getCountSql().contains("0.5"));
        assertFalse(r8.getLocationSql().contains("0.5"));

        List<AuditRule> defaults = AuditRules.build(new RuleProperties());
        assertEquals(defaults.size(), configured.size());
        for (int i = 0; i < defaults.size(); i++) {
            AuditRule d = defaults.get(i);
            AuditRule c = configured.get(i);
            assertEquals(d.getId(), c.getId());
            if (!"R8".equals(d.getId())) {
                assertEquals(d.getExpected(), c.getExpected(), d.getId() + " 期望值不应受罚金单价影响");
                assertEquals(d.getCountSql(), c.getCountSql(), d.getId() + " 判定 SQL 不应受罚金单价影响");
                assertEquals(d.getLocationSql(), c.getLocationSql(), d.getId() + " 定位 SQL 不应受罚金单价影响");
            }
        }
    }

    @Test
    @DisplayName("配置化不改变规则结构：仍 14 项检查 / 10 条规则，R8 编号/名称/层级/严重度/范围/排除说明不变")
    void build_keepsRuleStructureAndR8Metadata() {
        RuleProperties rules = new RuleProperties();
        rules.setFinePerDay(2.0);

        List<AuditRule> built = AuditRules.build(rules);
        assertEquals(14, built.size());
        long ruleGroups = built.stream().map(r -> r.getId().replaceAll("[a-z]$", "")).distinct().count();
        assertEquals(10, ruleGroups);

        AuditRule r8 = byId(built, "R8");
        assertNotNull(r8);
        assertEquals("R8", r8.getId());
        assertEquals("逾期罚金金额可重算", r8.getName());
        assertEquals("L3", r8.getLevel());
        assertEquals("低", r8.getSeverity());
        assertEquals("类型为逾期（type=1）且关联借阅已归还的罚金", r8.getScope());
        assertEquals("仅限 type=1；未归还记录不参与；赔偿类罚金（type=2/3）为手工定价，不参与重算", r8.getExcludeNote());
    }
}
