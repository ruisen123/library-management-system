package com.library.service;

import cn.hutool.crypto.digest.DigestUtil;
import com.library.annotation.RequireRole;
import com.library.common.LoginUser;
import com.library.common.constant.RoleConstant;
import com.library.common.exception.BusinessException;
import com.library.dto.LoginDTO;
import com.library.dto.PasswordDTO;
import com.library.dto.RegisterDTO;
import com.library.entity.SysUser;
import com.library.interceptor.AuthInterceptor;
import com.library.support.TestDb;
import com.library.support.TestDbInitializer;
import com.library.utils.JwtUtils;
import com.library.utils.UserContext;
import com.library.vo.LoginVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.method.HandlerMethod;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 认证与令牌核心不变量集成测试（真实 MySQL 测试库 library_db_junit + 完整 Spring 上下文）。
 *
 * 覆盖创新点③「密码指纹令牌失效」的代码侧机理，以及登录防爆破（失败计数 / 锁定只拦猜密码）、
 * 注册防提权与重复校验、拦截器 401/403 分支；HTTP 级行为仍由 test/ 下的 Python 套件覆盖。
 * 登录失败计数是进程内存静态表：每个用例用独立用户名，互不干扰。
 */
@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("AuthService / AuthInterceptor 核心不变量（注册 / 登录防护 / 密码指纹令牌失效）")
class AuthServiceIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final Pattern READER_NO = Pattern.compile("R\\d{10}");

    @Autowired
    private AuthService authService;

    @Autowired
    private UserService userService;

    @Autowired
    private AuthInterceptor authInterceptor;

    @Autowired
    private JwtUtils jwtUtils;

    @Autowired
    private JdbcTemplate jdbc;

    @Value("${jwt.header}")
    private String headerName;

    @BeforeEach
    void resetDb() {
        TestDb.reset();
        UserContext.clear();
    }

    @AfterEach
    void clearUserContext() {
        UserContext.clear();
    }

    // ---------- 辅助 ----------

    private RegisterDTO newRegister(String prefix) {
        int n = SEQ.incrementAndGet();
        long suffix = (System.nanoTime() / 1000 + n) % 100000000L;
        RegisterDTO dto = new RegisterDTO();
        dto.setUsername(prefix + String.format("%08d", suffix));
        dto.setPassword("abc12345");
        dto.setRealName("集成测试读者");
        dto.setPhone("139" + String.format("%08d", (suffix + 7919 * n) % 100000000L));
        dto.setGender(1);
        return dto;
    }

    private LoginVO login(String username, String password) {
        LoginDTO dto = new LoginDTO();
        dto.setUsername(username);
        dto.setPassword(password);
        return authService.login(dto);
    }

    private BusinessException expectFailure(String messagePart, Executable action) {
        BusinessException e = assertThrows(BusinessException.class, action);
        assertTrue(e.getMessage() != null && e.getMessage().contains(messagePart),
                "异常信息应包含「" + messagePart + "」，实际：" + e.getMessage());
        return e;
    }

    private static class AnyRoleController {
        @RequireRole({RoleConstant.ADMIN, RoleConstant.LIBRARIAN, RoleConstant.READER})
        public void handle() {
        }
    }

    private static class AdminOnlyController {
        @RequireRole({RoleConstant.ADMIN})
        public void handle() {
        }
    }

    private HandlerMethod handlerOf(Object bean) {
        try {
            return new HandlerMethod(bean, bean.getClass().getMethod("handle"));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean preHandle(String token, MockHttpServletResponse response, Object controller) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (token != null) {
            request.addHeader(headerName, token);
        }
        boolean passed = authInterceptor.preHandle(request, response, handlerOf(controller));
        if (passed) {
            UserContext.clear();
        }
        return passed;
    }

    // ---------- 注册 ----------

    @Test
    @DisplayName("注册成功：角色固定 READER、证号系统生成、BCrypt 入库、注册即登录令牌可用、留痕并生成欢迎通知")
    void register_success_createsReaderWithBcryptAndGeneratedReaderNo() {
        RegisterDTO dto = newRegister("authreg");

        LoginVO vo = authService.register(dto);

        assertNotNull(vo.getToken());
        assertFalse(vo.getToken().isBlank());
        SysUser user = vo.getUser();
        assertEquals(RoleConstant.READER, user.getRole());
        assertNotNull(user.getReaderNo());
        assertTrue(READER_NO.matcher(user.getReaderNo()).matches(), "readerNo=" + user.getReaderNo());

        String storedHash = jdbc.queryForObject("SELECT password FROM sys_user WHERE id = ?", String.class, user.getId());
        assertNotEquals("abc12345", storedHash);
        assertTrue(storedHash.startsWith("$2"), "密码应为 BCrypt 密文");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM operation_log WHERE operation = 'REGISTER' AND user_id = ?",
                Integer.class, user.getId()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE user_id = ? AND type = 6",
                Integer.class, user.getId()));

        assertEquals(user.getId(), jwtUtils.getUserId(vo.getToken()));
        assertNotNull(login(dto.getUsername(), dto.getPassword()).getToken());
    }

    @Test
    @DisplayName("注册：重复登录名被拒，且不产生第二条账号")
    void register_failsOnDuplicateUsername() {
        RegisterDTO first = newRegister("authdup");
        authService.register(first);

        RegisterDTO second = newRegister("authdup");
        second.setUsername(first.getUsername());
        expectFailure("登录名已存在", () -> authService.register(second));

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username = ?",
                Integer.class, first.getUsername()));
    }

    @Test
    @DisplayName("注册：重复手机号被拒")
    void register_failsOnDuplicatePhone() {
        RegisterDTO first = newRegister("authph");
        authService.register(first);

        RegisterDTO second = newRegister("authph");
        second.setPhone(first.getPhone());
        expectFailure("手机号已注册", () -> authService.register(second));
    }

    // ---------- 登录 ----------

    @Test
    @DisplayName("登录成功：令牌携带当前密码指纹（SHA256(密码哈希)），拦截器放行")
    void login_success_tokenCarriesPasswordFingerprint() throws Exception {
        LoginVO vo = login("admin", "123456");

        assertNotNull(vo.getToken());
        String pwdHash = jdbc.queryForObject("SELECT password FROM sys_user WHERE id = 1", String.class);
        assertEquals(DigestUtil.sha256Hex(pwdHash), jwtUtils.getPwdFingerprint(vo.getToken()));
        assertEquals(1L, jwtUtils.getUserId(vo.getToken()));

        MockHttpServletResponse resp = new MockHttpServletResponse();
        assertTrue(preHandle(vo.getToken(), resp, new AnyRoleController()));
    }

    @Test
    @DisplayName("登录失败：错误口令不签发令牌并写入 LOGIN_FAIL 审计；随后正确口令可登录")
    void login_wrongPassword_rejectedAndAudited() {
        RegisterDTO reg = newRegister("authwp");
        LoginVO registered = authService.register(reg);
        String username = registered.getUser().getUsername();

        expectFailure("登录名或密码错误", () -> login(username, "wrongpass1"));

        assertTrue(jdbc.queryForObject(
                "SELECT COUNT(*) FROM operation_log WHERE operation = 'LOGIN_FAIL' AND detail LIKE ?",
                Integer.class, "%" + username + "%") >= 1);
        assertNotNull(login(username, reg.getPassword()).getToken());
    }

    @Test
    @DisplayName("防爆破：同一用户名连续 5 次错口令后锁定；锁定期内错误口令被拒，但正确口令仍可登录")
    void login_locksAfterFiveFailures_correctPasswordStillAllowed() {
        RegisterDTO reg = newRegister("authlock");
        LoginVO vo = authService.register(reg);
        String username = vo.getUser().getUsername();

        for (int i = 0; i < 5; i++) {
            expectFailure("登录名或密码错误", () -> login(username, "wrongpass1"));
        }
        // 第 6 次错误尝试：命中锁定分支
        expectFailure("登录失败次数过多", () -> login(username, "wrongpass1"));
        // 设计要点：先验密码再判锁定——锁定期内正确口令仍允许登录（避免被恶意锁死在门外）
        assertNotNull(login(username, reg.getPassword()).getToken());
        // 成功登录会清除失败记录：再错一次回到普通失败提示而非锁定提示
        expectFailure("登录名或密码错误", () -> login(username, "wrongpass1"));
    }

    // ---------- 密码指纹令牌失效（创新点③） ----------

    @Test
    @DisplayName("改密后旧令牌立即失效（指纹不匹配 → 401）；新口令登录的新令牌可用、旧口令失效")
    void changePassword_invalidatesOldTokenByFingerprint() throws Exception {
        RegisterDTO reg = newRegister("authfp");
        LoginVO vo = authService.register(reg);
        SysUser user = vo.getUser();
        String oldToken = vo.getToken();

        MockHttpServletResponse before = new MockHttpServletResponse();
        assertTrue(preHandle(oldToken, before, new AnyRoleController()));

        // 以本人身份修改密码（UserService.updatePassword 从 UserContext 取当前用户）
        UserContext.set(new LoginUser(user.getId(), user.getUsername(), user.getRealName(), RoleConstant.READER));
        PasswordDTO pwd = new PasswordDTO();
        pwd.setOldPassword(reg.getPassword());
        pwd.setNewPassword("newpass123");
        userService.updatePassword(pwd);
        UserContext.clear();

        MockHttpServletResponse after = new MockHttpServletResponse();
        assertFalse(preHandle(oldToken, after, new AnyRoleController()), "改密后旧令牌必须被拦截");
        assertTrue(after.getContentAsString().contains("401"));
        assertTrue(after.getContentAsString().contains("登录已过期"));

        expectFailure("登录名或密码错误", () -> login(user.getUsername(), reg.getPassword()));
        LoginVO relogin = login(user.getUsername(), "newpass123");
        MockHttpServletResponse fresh = new MockHttpServletResponse();
        assertTrue(preHandle(relogin.getToken(), fresh, new AnyRoleController()));
    }

    // ---------- 拦截器 401 / 403 ----------

    @Test
    @DisplayName("无令牌访问受保护接口：返回业务码 401")
    void interceptor_rejectsMissingTokenWith401() throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();

        assertFalse(preHandle(null, resp, new AnyRoleController()));
        assertTrue(resp.getContentAsString().contains("401"));
    }

    @Test
    @DisplayName("账号被冻结后：已签发令牌立即被拦截（401 账号已冻结）")
    void interceptor_rejectsTokenAfterAccountFrozen() throws Exception {
        RegisterDTO reg = newRegister("authfrz");
        LoginVO vo = authService.register(reg);
        jdbc.update("UPDATE sys_user SET status = 0 WHERE id = ?", vo.getUser().getId());

        MockHttpServletResponse resp = new MockHttpServletResponse();
        assertFalse(preHandle(vo.getToken(), resp, new AnyRoleController()));
        assertTrue(resp.getContentAsString().contains("401"));
        assertTrue(resp.getContentAsString().contains("账号已冻结"));
    }

    @Test
    @DisplayName("角色越权：读者令牌访问仅管理员接口返回 403（默认拒绝）")
    void interceptor_rejectsReaderOnAdminOnlyHandlerWith403() throws Exception {
        RegisterDTO reg = newRegister("auth403");
        LoginVO vo = authService.register(reg);

        MockHttpServletResponse resp = new MockHttpServletResponse();
        assertFalse(preHandle(vo.getToken(), resp, new AdminOnlyController()));
        assertTrue(resp.getContentAsString().contains("403"));
    }
}
