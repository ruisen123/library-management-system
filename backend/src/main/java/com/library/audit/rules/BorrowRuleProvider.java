package com.library.audit.rules;

import com.library.audit.AuditRule;
import com.library.config.RuleProperties;

import java.util.List;

/**
 * 借阅流水 / 库存 / 读者在借数规则族（R1–R5）。
 */
public class BorrowRuleProvider implements AuditRuleProvider {

    @Override
    public List<AuditRule> rules(RuleProperties properties) {
        return List.of(
                new AuditRule("R1", "图书库存自洽", "L1", "高",
                        "全部图书（含已逻辑删除）",
                        "馆藏总册数 = 可借册数 + 在借册数 + 已赔偿册数",
                        "",
                        "SELECT COUNT(*) FROM book b LEFT JOIN (SELECT book_id,COUNT(*) c FROM borrow_record WHERE status IN(1,3) GROUP BY book_id) t ON t.book_id=b.id WHERE (b.total_stock-b.stock)<>COALESCE(t.c,0);",
                        "SELECT CONCAT('bookId=', b.id) FROM book b LEFT JOIN (SELECT book_id,COUNT(*) c FROM borrow_record WHERE status IN(1,3) GROUP BY book_id) t ON t.book_id=b.id WHERE (b.total_stock-b.stock)<>COALESCE(t.c,0) LIMIT 5"),

                new AuditRule("R2", "读者在借数一致", "L1", "高",
                        "读者角色账号（role='READER'，含已逻辑删除）",
                        "在借册数 = 该读者状态为在借的流水条数",
                        "",
                        "SELECT COUNT(*) FROM sys_user u WHERE u.role='READER' AND u.borrowed_count<>(SELECT COUNT(*) FROM borrow_record br WHERE br.user_id=u.id AND br.status=1);",
                        "SELECT CONCAT('userId=', u.id) FROM sys_user u WHERE u.role='READER' AND u.borrowed_count<>(SELECT COUNT(*) FROM borrow_record br WHERE br.user_id=u.id AND br.status=1) LIMIT 5"),

                new AuditRule("R3", "在借记录无归还日期", "L3", "低",
                        "状态为在借（status=1）的借阅流水",
                        "在借记录不应有归还日期",
                        "不含已赔偿（status=3）：赔偿办理时不写归还日期，演示数据中该状态亦存在归还日期，两头不一致故不纳入",
                        "SELECT COUNT(*) FROM borrow_record WHERE status=1 AND return_date IS NOT NULL;",
                        "SELECT CONCAT('recordId=', id) FROM borrow_record WHERE status=1 AND return_date IS NOT NULL LIMIT 5"),

                new AuditRule("R4", "已还记录有归还日期", "L3", "低",
                        "状态为已还（status=2）的借阅流水",
                        "已还记录应有归还日期，且不早于借出日期",
                        "不含已赔偿（status=3）：同 R3 的排除理由",
                        "SELECT COUNT(*) FROM borrow_record WHERE status=2 AND (return_date IS NULL OR return_date<borrow_date);",
                        "SELECT CONCAT('recordId=', id) FROM borrow_record WHERE status=2 AND (return_date IS NULL OR return_date<borrow_date) LIMIT 5"),

                new AuditRule("R5", "日期顺序正确", "L3", "低",
                        "全部借阅流水",
                        "应还日期不早于借出日期",
                        "",
                        "SELECT COUNT(*) FROM borrow_record WHERE due_date<borrow_date;",
                        "SELECT CONCAT('recordId=', id) FROM borrow_record WHERE due_date<borrow_date LIMIT 5")
        );
    }
}
