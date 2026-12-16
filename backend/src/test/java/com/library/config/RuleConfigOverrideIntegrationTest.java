package com.library.config;

import com.library.audit.AuditRule;
import com.library.audit.AuditRules;
import com.library.support.TestDbInitializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * libms.rules 可配置性验证：覆写 fine-per-day=1.0 后，配置绑定与巡检 R8（文案 + 两条 SQL）同时跟随。
 */
@SpringBootTest(properties = "libms.rules.fine-per-day=1.0")
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("libms.rules 可配置：fine-per-day=1.0 时巡检 R8 文案与 SQL 同源跟随")
class RuleConfigOverrideIntegrationTest {

    @Autowired
    private RuleProperties ruleProperties;

    @AfterAll
    static void restoreDefaultAuditRules() {
        // 静态规则表已由本 Spring 上下文刷新为 1.0；恢复默认配置，避免影响同 JVM 后续测试类
        AuditRules.refresh(new RuleProperties());
    }

    @Test
    @DisplayName("配置覆盖生效：RuleProperties.finePerDay=1.0，R8 文案/判定/定位 SQL 全为 1.0 且无 0.5 残留")
    void finePerDayOverride_flowsIntoAuditR8() {
        assertEquals(1.0, ruleProperties.getFinePerDay());

        AuditRule r8 = AuditRules.byId("R8");
        assertNotNull(r8);
        assertEquals("金额 = 逾期天数 × 1.0 元（逾期天数=归还日期-应还日期）", r8.getExpected());
        assertTrue(r8.getCountSql().contains("ROUND(DATEDIFF(br.return_date,br.due_date)*1.0,2)"), r8.getCountSql());
        assertTrue(r8.getLocationSql().contains("ROUND(DATEDIFF(br.return_date,br.due_date)*1.0,2)"), r8.getLocationSql());
        assertFalse(r8.getExpected().contains("0.5"));
        assertFalse(r8.getCountSql().contains("0.5"));
        assertFalse(r8.getLocationSql().contains("0.5"));

        assertEquals(14, AuditRules.CHECK_COUNT);
        assertEquals(10, AuditRules.RULE_COUNT);
    }
}
