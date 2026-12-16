package com.library.audit.rules;

import com.library.audit.AuditRule;
import com.library.config.RuleProperties;

import java.util.List;

/**
 * 软删可见性规则族（R10a–R10d）：每条规则自行声明是否包含已逻辑删除数据。
 */
public class SoftDeleteRuleProvider implements AuditRuleProvider {

    @Override
    public List<AuditRule> rules(RuleProperties properties) {
        return List.of(
                new AuditRule("R10a", "已删图书无在借流水", "L2", "中",
                        "已逻辑删除（deleted=1）的图书及其借阅流水",
                        "已删除图书不应存在在借（status=1）流水",
                        "已删图书的已还流水不判异常（属合法历史留痕）",
                        "SELECT COUNT(*) FROM book b WHERE b.deleted=1 AND EXISTS(SELECT 1 FROM borrow_record br WHERE br.book_id=b.id AND br.status=1);",
                        "SELECT CONCAT('bookId=', b.id) FROM book b WHERE b.deleted=1 AND EXISTS(SELECT 1 FROM borrow_record br WHERE br.book_id=b.id AND br.status=1) LIMIT 5"),

                new AuditRule("R10b", "已删用户无在借或欠费", "L2", "中",
                        "已逻辑删除（deleted=1）的用户",
                        "已删除用户不应存在在借流水或未缴罚金",
                        "已删用户的已还流水不判异常（属合法历史留痕）",
                        "SELECT COUNT(*) FROM sys_user u WHERE u.deleted=1 AND (EXISTS(SELECT 1 FROM borrow_record br WHERE br.user_id=u.id AND br.status=1) OR EXISTS(SELECT 1 FROM fine_record f WHERE f.user_id=u.id AND f.status=1));",
                        "SELECT CONCAT('userId=', u.id) FROM sys_user u WHERE u.deleted=1 AND (EXISTS(SELECT 1 FROM borrow_record br WHERE br.user_id=u.id AND br.status=1) OR EXISTS(SELECT 1 FROM fine_record f WHERE f.user_id=u.id AND f.status=1)) LIMIT 5"),

                new AuditRule("R10c", "已删分类不被未删图书引用", "L2", "中",
                        "已逻辑删除（deleted=1）的分类",
                        "已删除分类不应被未删除图书引用",
                        "已删图书引用已删分类不判异常（属合法历史）",
                        "SELECT COUNT(*) FROM category c WHERE c.deleted=1 AND EXISTS(SELECT 1 FROM book b WHERE b.category_id=c.id AND b.deleted=0);",
                        "SELECT CONCAT('categoryId=', c.id) FROM category c WHERE c.deleted=1 AND EXISTS(SELECT 1 FROM book b WHERE b.category_id=c.id AND b.deleted=0) LIMIT 5"),

                new AuditRule("R10d", "已删出版社不被未删图书引用", "L2", "中",
                        "已逻辑删除（deleted=1）的出版社",
                        "已删除出版社不应被未删除图书引用",
                        "已删图书引用已删出版社不判异常（属合法历史）",
                        "SELECT COUNT(*) FROM publisher p WHERE p.deleted=1 AND EXISTS(SELECT 1 FROM book b WHERE b.publisher_id=p.id AND b.deleted=0);",
                        "SELECT CONCAT('publisherId=', p.id) FROM publisher p WHERE p.deleted=1 AND EXISTS(SELECT 1 FROM book b WHERE b.publisher_id=p.id AND b.deleted=0) LIMIT 5")
        );
    }
}
