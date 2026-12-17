package com.library.service;

import com.library.common.exception.BusinessException;
import com.library.dto.LoginDTO;
import com.library.dto.UserDTO;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.UserContext;
import com.library.vo.LoginVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用户新增/编辑的输入规范化回归（真实 MySQL 测试库）：
 * 1) 管理员新增用户时登录名、手机号去除首尾空白后入库，并与登录入口口径一致可正常登录；
 * 2) 空/纯空白手机号归一为 NULL，多个未填手机号的账号不会互相冲突；
 * 3) 登录名、手机号唯一性校验按规范化后的值进行；
 * 4) 编辑用户时手机号同样规范化并查重，空白归一为 NULL，其余字段不受影响。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("UserService 登录名与手机号输入规范化（真实 MySQL 测试库）")
class UserInputNormalizationIntegrationTest {

    @Autowired
    private UserService userService;

    @Autowired
    private AuthService authService;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetDb() {
        TestDb.reset();
        UserContext.clear();
    }

    @AfterEach
    void clearUserContext() {
        UserContext.clear();
    }

    private UserDTO reader(String username, String phone) {
        UserDTO dto = new UserDTO();
        dto.setUsername(username);
        dto.setPassword("abc12345");
        dto.setRealName("规范化测试读者");
        dto.setRole("READER");
        dto.setGender(1);
        dto.setPhone(phone);
        return dto;
    }

    private Long idOf(String username) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM sys_user WHERE username = ? AND deleted = 0", Long.class, username);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private long userCount() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE deleted = 0", Long.class);
        return n == null ? 0L : n;
    }

    private String phoneOf(long id) {
        return jdbc.queryForObject("SELECT phone FROM sys_user WHERE id = ?", String.class, id);
    }

    private UserDTO updateForm(long id, String phone) {
        UserDTO dto = new UserDTO();
        dto.setId(id);
        dto.setRealName("规范化测试读者");
        dto.setRole("READER");
        dto.setGender(1);
        dto.setPhone(phone);
        return dto;
    }

    @Test
    @DisplayName("新增用户：登录名与手机号去除首尾空白后入库，且规范化后的登录名可正常登录")
    void add_trimsUsernameAndPhone_andAccountCanLogin() {
        userService.add(reader("  normreader  ", " 13800001111 "));

        Long id = idOf("normreader");
        assertNotNull(id, "应以去除空白后的登录名 normreader 入库");
        assertEquals("normreader", jdbc.queryForObject(
                "SELECT username FROM sys_user WHERE id = ?", String.class, id),
                "库内登录名应为去除空白的 normreader");
        assertEquals("13800001111", phoneOf(id), "库内手机号应为去除空白的 13800001111");

        LoginDTO loginDTO = new LoginDTO();
        loginDTO.setUsername("normreader");
        loginDTO.setPassword("abc12345");
        LoginVO vo = authService.login(loginDTO);
        assertNotNull(vo, "用规范化登录名应能登录成功");
        assertNotNull(vo.getToken(), "登录成功应返回令牌");
        assertEquals(id, vo.getUser().getId(), "登录应命中新增的读者账号");
    }

    @Test
    @DisplayName("新增用户：空/纯空白手机号归一为 NULL，多个未填手机号的账号可同时新增")
    void add_blankPhoneStoredAsNull() {
        userService.add(reader("blankphone1", "   "));
        userService.add(reader("blankphone2", null));

        Long id1 = idOf("blankphone1");
        Long id2 = idOf("blankphone2");
        assertNotNull(id1, "纯空白手机号的读者应新增成功");
        assertNotNull(id2, "null 手机号的读者应新增成功");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE id = ? AND phone IS NULL", Integer.class, id1).intValue(),
                "纯空白手机号应归一为 NULL");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE id = ? AND phone IS NULL", Integer.class, id2).intValue(),
                "null 手机号应存为 NULL");
    }

    @Test
    @DisplayName("新增用户：登录名/手机号查重按规范化值命中，失败时不留新记录")
    void add_duplicateCheckUsesNormalizedValues() {
        userService.add(reader("normreader", "13800001111"));
        long countAfterFirst = userCount();

        UserDTO dupUsername = reader(" normreader ", "13900002222");
        BusinessException e1 = assertThrows(BusinessException.class, () -> userService.add(dupUsername));
        assertTrue(e1.getMessage() != null && e1.getMessage().contains("登录名已存在"),
                "带空白的同名登录名应被判重，实际：" + e1.getMessage());
        assertEquals(countAfterFirst, userCount(), "登录名查重失败不应写入新用户");

        UserDTO dupPhone = reader("otherreader", " 13800001111 ");
        BusinessException e2 = assertThrows(BusinessException.class, () -> userService.add(dupPhone));
        assertTrue(e2.getMessage() != null && e2.getMessage().contains("该手机号已存在"),
                "带空白的相同手机号应被判重，实际：" + e2.getMessage());
        assertEquals(countAfterFirst, userCount(), "手机号查重失败不应写入新用户");
    }

    @Test
    @DisplayName("编辑用户：手机号 trim 后查重、入库，空白归一为 NULL，冲突时库内保持原值")
    void update_normalizesPhoneAndChecksDuplicates() {
        userService.add(reader("readerA", "13800001111"));
        userService.add(reader("readerB", "13900002222"));
        Long idB = idOf("readerB");
        assertNotNull(idB, "读者 B 应新增成功");

        UserDTO conflict = updateForm(idB, " 13800001111 ");
        BusinessException e = assertThrows(BusinessException.class, () -> userService.update(conflict));
        assertTrue(e.getMessage() != null && e.getMessage().contains("该手机号已存在"),
                "编辑为他人手机号（带空白）应被判重，实际：" + e.getMessage());
        assertEquals("13900002222", phoneOf(idB), "查重失败后库内手机号应保持原值");

        userService.update(updateForm(idB, " 13900003333 "));
        assertEquals("13900003333", phoneOf(idB), "编辑成功的手机号应去除首尾空白后入库");

        userService.update(updateForm(idB, "   "));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE id = ? AND phone IS NULL", Integer.class, idB).intValue(),
                "编辑为纯空白手机号应归一为 NULL");
    }
}
