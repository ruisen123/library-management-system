package com.library.controller;

import com.library.annotation.RequireRole;
import com.library.common.Result;
import com.library.common.constant.RoleConstant;
import com.library.config.RuleProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 借阅规则控制器（只读展示，规则值来自 application.yml 的 libms.rules.*）
 */
@RestController
@RequestMapping("/rule")
@RequiredArgsConstructor
// 本控制器只有 GET /config（只读展示规则配置），对三角色开放读权限：
// 馆员需要向读者解释规则，读者也需要自己查规则；无写端点，放开读无风险
@RequireRole({RoleConstant.ADMIN, RoleConstant.LIBRARIAN, RoleConstant.READER})
@Tag(name = "11-借阅规则模块")
public class RuleController {

    private final RuleProperties ruleProperties;

    @GetMapping("/config")
    @Operation(summary = "借阅规则配置（只读）")
    public Result<Map<String, Object>> config() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("maxBorrow", ruleProperties.getMaxBorrow());
        map.put("borrowDays", ruleProperties.getBorrowDays());
        map.put("renewDays", ruleProperties.getRenewDays());
        map.put("finePerDay", ruleProperties.getFinePerDay());
        return Result.ok(map);
    }
}
