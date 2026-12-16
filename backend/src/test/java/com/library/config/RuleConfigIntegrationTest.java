package com.library.config;

import com.library.audit.AuditRule;
import com.library.audit.AuditRules;
import com.library.common.Result;
import com.library.controller.RuleController;
import com.library.support.TestDbInitializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 业务规则配置的 Spring 绑定集成测试（真实 MySQL 测试库 library_db_junit，绝不触碰 library_db）。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("业务规则配置：yml 绑定 / GET /rule/config 响应不变 / 巡检 R8 同源")
class RuleConfigIntegrationTest {

    @Autowired
    private RuleProperties ruleProperties;

    @Autowired
    private RuleController ruleController;

    @Autowired
    private Environment environment;

    @Test
    @DisplayName("application.yml 显式声明 libms.rules.* 五项，默认 30/30/5/0.5/7 绑定到 RuleProperties")
    void ymlDefaults_boundToRuleProperties() {
        assertEquals("30", environment.getProperty("libms.rules.borrow-days"));
        assertEquals("30", environment.getProperty("libms.rules.renew-days"));
        assertEquals("5", environment.getProperty("libms.rules.max-borrow"));
        assertEquals("0.5", environment.getProperty("libms.rules.fine-per-day"));
        assertEquals("7", environment.getProperty("libms.rules.ready-hold-days"));

        assertEquals(30, ruleProperties.getBorrowDays());
        assertEquals(30, ruleProperties.getRenewDays());
        assertEquals(5, ruleProperties.getMaxBorrow());
        assertEquals(0.5, ruleProperties.getFinePerDay());
        assertEquals(7, ruleProperties.getReadyHoldDays());
    }

    @Test
    @DisplayName("GET /rule/config：响应键顺序与默认值不变（maxBorrow/borrowDays/renewDays/finePerDay）")
    void ruleConfigEndpoint_keysAndDefaultsUnchanged() {
        Result<Map<String, Object>> result = ruleController.config();

        assertEquals(200, result.getCode());
        Map<String, Object> data = result.getData();
        assertEquals(List.of("maxBorrow", "borrowDays", "renewDays", "finePerDay"),
                new ArrayList<>(data.keySet()));
        assertEquals(5, data.get("maxBorrow"));
        assertEquals(30, data.get("borrowDays"));
        assertEquals(30, data.get("renewDays"));
        assertEquals(0.5, ((Number) data.get("finePerDay")).doubleValue());
    }

    @Test
    @DisplayName("启动绑定后规则表与配置同源：R8 文案/SQL 用同一 0.5，仍 10 规则 / 14 检查")
    void auditRules_refreshedFromBoundConfiguration() {
        AuditRule r8 = AuditRules.byId("R8");
        assertNotNull(r8);
        assertEquals("金额 = 逾期天数 × 0.5 元（逾期天数=归还日期-应还日期）", r8.getExpected());
        assertTrue(r8.getCountSql().contains("ROUND(DATEDIFF(br.return_date,br.due_date)*0.5,2)"), r8.getCountSql());
        assertTrue(r8.getLocationSql().contains("ROUND(DATEDIFF(br.return_date,br.due_date)*0.5,2)"), r8.getLocationSql());

        assertEquals(14, AuditRules.CHECK_COUNT);
        assertEquals(10, AuditRules.RULE_COUNT);
        assertEquals(14, AuditRules.ALL.size());
    }
}
