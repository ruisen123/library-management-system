package com.library.common.exception;

import com.library.common.Result;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 全局异常处理器的业务码契约（纯逻辑，不起 Spring 容器）：
 * 业务规则失败 500 与未预期系统异常 503 必须区分开（2026-10-23 审查 P2-1）。
 */
@DisplayName("GlobalExceptionHandler：业务失败 500 与系统异常 503 分码")
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("业务异常保持业务失败码 500 并透传提示信息")
    void businessException_returns500WithMessage() {
        Result<Void> r = handler.handleBusinessException(new BusinessException("库存不足，无法借书"));
        assertEquals(500, r.getCode());
        assertEquals("库存不足，无法借书", r.getMsg());
    }

    @Test
    @DisplayName("未预期异常返回独立系统错误码 503，不再与业务失败同码、不泄露内部细节")
    void unexpectedException_returns503WithoutDetails() {
        Result<Void> r = handler.handleException(new RuntimeException("jdbc connection refused: secret-detail"));
        assertEquals(503, r.getCode());
        assertEquals("系统繁忙，请稍后重试", r.getMsg());
    }
}
