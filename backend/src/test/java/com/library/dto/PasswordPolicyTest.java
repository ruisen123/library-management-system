package com.library.dto;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自助改密 PasswordDTO 的 Bean Validation 规则单元测试，不启动 Spring 容器、不连库。
 */
@DisplayName("PasswordDTO：自助改密新口令强度与注册同口径")
class PasswordPolicyTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void init() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void close() {
        if (factory != null) {
            factory.close();
        }
    }

    private static PasswordDTO of(String oldPassword, String newPassword) {
        PasswordDTO dto = new PasswordDTO();
        dto.setOldPassword(oldPassword);
        dto.setNewPassword(newPassword);
        return dto;
    }

    private static Set<String> messagesOf(PasswordDTO dto, String field) {
        return validator.validate(dto).stream()
                .filter(v -> field.equals(v.getPropertyPath().toString()))
                .map(ConstraintViolation::getMessage)
                .collect(Collectors.toSet());
    }

    private static boolean mentionsPolicy(Set<String> messages) {
        return messages.stream().anyMatch(m -> m.contains("8-30") || m.contains("新密码"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc12345", "Abcdefg1", "newpass123", "Z9z9Z9z9"})
    @DisplayName("8-30 位且同时包含字母和数字的口令通过")
    void acceptsStrongPasswords(String newPassword) {
        PasswordDTO dto = of("oldpass", newPassword);
        assertTrue(validator.validate(dto).isEmpty(),
                () -> "不应有违规: " + messagesOf(dto, "newPassword"));
    }

    @Test
    @DisplayName("30 位边界口令通过（8 位下界由参数化用例 abc12345 覆盖）")
    void acceptsMaxLengthBoundary() {
        String newPassword = "A1" + "x".repeat(28);
        assertEquals(30, newPassword.length());
        PasswordDTO dto = of("oldpass", newPassword);
        assertTrue(validator.validate(dto).isEmpty(),
                () -> "不应有违规: " + messagesOf(dto, "newPassword"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"123456", "abc1234", "abcdefgh", "12345678"})
    @DisplayName("过短、纯字母或纯数字口令被拒")
    void rejectsWeakPasswords(String newPassword) {
        PasswordDTO dto = of("oldpass", newPassword);
        Set<String> messages = messagesOf(dto, "newPassword");
        assertFalse(messages.isEmpty(), "应产生 newPassword 违规: " + newPassword);
        assertTrue(messages.stream().anyMatch(m -> m.contains("8-30")),
                () -> "违规文案应提示 8-30 位: " + messages);
    }

    @Test
    @DisplayName("31 位超长口令被拒")
    void rejectsOverLengthPassword() {
        String newPassword = "A1" + "x".repeat(29);
        assertEquals(31, newPassword.length());
        PasswordDTO dto = of("oldpass", newPassword);
        Set<String> messages = messagesOf(dto, "newPassword");
        assertFalse(messages.isEmpty());
        assertTrue(messages.stream().anyMatch(m -> m.contains("8-30")),
                () -> "违规文案应提示 8-30 位: " + messages);
    }

    @Test
    @DisplayName("纯空白新密码被拒")
    void rejectsBlankNewPassword() {
        PasswordDTO dto = of("oldpass", "        ");
        Set<String> messages = messagesOf(dto, "newPassword");
        assertFalse(messages.isEmpty());
        assertTrue(mentionsPolicy(messages), () -> "违规文案应指向新密码规则: " + messages);
    }

    @Test
    @DisplayName("原密码为空仍触发 @NotBlank 违规")
    void rejectsBlankOldPassword() {
        PasswordDTO dto = of("  ", "abc12345");
        Set<String> messages = messagesOf(dto, "oldPassword");
        assertTrue(messages.contains("原密码不能为空"), () -> "应提示原密码不能为空: " + messages);
    }
}
