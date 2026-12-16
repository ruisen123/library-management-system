package com.library.audit.rules;

import com.library.audit.AuditRule;
import com.library.config.RuleProperties;

import java.math.BigDecimal;
import java.util.List;

/**
 * 罚金规则族（R6–R9b）。
 *
 * R8 的罚金单价来自 {@link RuleProperties#getFinePerDay()}（libms.rules.fine-per-day）：
 * 期望值文案与判定/定位 SQL 共用同一个 finePerDay 字面量（业务与巡检同源，避免多源数字漂移）。
 */
public class FineRuleProvider implements AuditRuleProvider {

    @Override
    public List<AuditRule> rules(RuleProperties properties) {
        // 用 toPlainString 保留小数位（如 1.0 不写成 1），文案与两条 SQL 用同一字面量
        String finePerDay = BigDecimal.valueOf(properties.getFinePerDay()).toPlainString();
        return List.of(
                new AuditRule("R6", "罚金归属一致", "L3", "低",
                        "全部罚金记录及其关联借阅",
                        "罚金归属读者与关联借阅的读者一致",
                        "",
                        "SELECT COUNT(*) FROM fine_record f JOIN borrow_record br ON br.id=f.borrow_id WHERE f.user_id<>br.user_id;",
                        "SELECT CONCAT('fineId=', f.id, ', fineUserId=', f.user_id, ', borrowUserId=', br.user_id) FROM fine_record f JOIN borrow_record br ON br.id=f.borrow_id WHERE f.user_id<>br.user_id LIMIT 5"),

                new AuditRule("R7", "缴纳状态与时间配套", "L3", "低",
                        "全部罚金记录",
                        "已缴（status=2）必有缴纳时间；未缴（status=1）必无缴纳时间",
                        "",
                        "SELECT COUNT(*) FROM fine_record WHERE (status=2 AND paid_time IS NULL) OR (status=1 AND paid_time IS NOT NULL);",
                        "SELECT CONCAT('fineId=', id, ', status=', status) FROM fine_record WHERE (status=2 AND paid_time IS NULL) OR (status=1 AND paid_time IS NOT NULL) LIMIT 5"),

                new AuditRule("R8", "逾期罚金金额可重算", "L3", "低",
                        "类型为逾期（type=1）且关联借阅已归还的罚金",
                        "金额 = 逾期天数 × " + finePerDay + " 元（逾期天数=归还日期-应还日期）",
                        "仅限 type=1；未归还记录不参与；赔偿类罚金（type=2/3）为手工定价，不参与重算",
                        "SELECT COUNT(*) FROM fine_record f JOIN borrow_record br ON br.id=f.borrow_id WHERE f.type=1 AND br.return_date IS NOT NULL AND f.amount<>ROUND(DATEDIFF(br.return_date,br.due_date)*" + finePerDay + ",2);",
                        "SELECT CONCAT('fineId=', f.id) FROM fine_record f JOIN borrow_record br ON br.id=f.borrow_id WHERE f.type=1 AND br.return_date IS NOT NULL AND f.amount<>ROUND(DATEDIFF(br.return_date,br.due_date)*" + finePerDay + ",2) LIMIT 5"),

                new AuditRule("R9a", "已赔偿记录必有赔偿罚金", "L3", "低",
                        "状态为已赔偿（status=3）的借阅流水",
                        "已赔偿记录应存在关联的赔偿类罚金（type∈{2,3}）",
                        "",
                        "SELECT COUNT(*) FROM borrow_record br WHERE br.status=3 AND NOT EXISTS(SELECT 1 FROM fine_record f WHERE f.borrow_id=br.id AND f.type IN(2,3));",
                        "SELECT CONCAT('recordId=', br.id) FROM borrow_record br WHERE br.status=3 AND NOT EXISTS(SELECT 1 FROM fine_record f WHERE f.borrow_id=br.id AND f.type IN(2,3)) LIMIT 5"),

                new AuditRule("R9b", "赔偿罚金必有已赔偿记录", "L3", "低",
                        "类型为赔偿（type∈{2,3}）的罚金及其关联借阅",
                        "赔偿类罚金对应的借阅记录应为已赔偿状态",
                        "",
                        "SELECT COUNT(*) FROM fine_record f JOIN borrow_record br ON br.id=f.borrow_id WHERE f.type IN(2,3) AND br.status<>3;",
                        "SELECT CONCAT('fineId=', f.id, ', recordId=', br.id) FROM fine_record f JOIN borrow_record br ON br.id=f.borrow_id WHERE f.type IN(2,3) AND br.status<>3 LIMIT 5")
        );
    }
}
