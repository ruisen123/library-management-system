package com.library.utils;

import cn.hutool.crypto.digest.DigestUtil;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 已注销令牌黑名单（服务端登出）。
 *
 * 退出登录时把令牌的 SHA-256 摘要连同其过期时间记入内存；拦截器命中即按 401 拒绝。
 * 只存摘要不存原文，避免内存转储泄露可用令牌。
 * 单实例部署（与登录失败计数保护、注册限流同口径）：进程重启后黑名单清空，
 * 已注销但未过期的令牌会重新可用；令牌本身仍受密码指纹约束（改密即失效）。
 */
@Component
public class TokenBlacklist {

    /** 摘要 → 令牌过期时间戳（毫秒） */
    private final Map<String, Long> revoked = new ConcurrentHashMap<>();
    private static final int CLEANUP_THRESHOLD = 1024;

    /** 吊销令牌直到其自然过期；已过期的令牌无需登记 */
    public void revoke(String token, long expireAtMillis) {
        if (token == null || token.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (expireAtMillis <= now) {
            return;
        }
        revoked.put(DigestUtil.sha256Hex(token), expireAtMillis);
        if (revoked.size() > CLEANUP_THRESHOLD) {
            revoked.entrySet().removeIf(e -> e.getValue() <= now);
        }
    }

    /** 令牌是否已被吊销（过期的登记顺手清理） */
    public boolean isRevoked(String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        String key = DigestUtil.sha256Hex(token);
        Long expireAt = revoked.get(key);
        if (expireAt == null) {
            return false;
        }
        if (expireAt <= System.currentTimeMillis()) {
            revoked.remove(key);
            return false;
        }
        return true;
    }
}
