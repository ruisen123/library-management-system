package com.library.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;

/**
 * 接口文档面开关。
 *
 * 背景：knife4j / springdoc 的四组自带开关实测都无法关闭 /doc.html 与 /v3/api-docs
 * （静态资源由依赖内的 META-INF/resources 提供），此前生产关闭完全依赖 Nginx。
 * 直连 8080 时匿名者可读全部接口清单与字段结构，等于把攻击面地图递出去。
 * 本过滤器在应用层兜底：app.api-docs.enabled=false 时直接返回 404。
 */
@Component
@Order(Integer.MIN_VALUE + 2)
public class ApiDocsAccessFilter extends OncePerRequestFilter {

    private static final String[] DOC_PATHS = {
            "/doc.html", "/v3/api-docs", "/swagger-ui", "/webjars"
    };

    @Value("${app.api-docs.enabled:true}")
    private boolean enabled;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (enabled) {
            chain.doFilter(request, response);
            return;
        }
        if (isDocsRequest(request)) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":404,\"msg\":\"接口不存在\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    /**
     * 不能用原始 request.getRequestURI() 做前缀判断：它保留 %XX 原样编码，而 Tomcat 在映射前
     * 会先解码、去掉 ; 路径参数、合并重复斜杠并归一化 ./ 与 ../，于是 /%64oc.html 这类编码路径
     * 不命中原始字符串前缀判断，却仍会被映射到 /doc.html 等文档资源。
     * 对两个与容器实际映射等价的路径来源分别判定，任一命中即视为文档请求：
     * 1) getServletPath()：Tomcat 解码并归一化后的映射路径（覆盖 ./、../、重复斜杠、路径参数）；
     * 2) UrlPathHelper.getPathWithinApplication()：Spring 解码、去路径参数、合并重复斜杠后的应用内路径。
     */
    private static boolean isDocsRequest(HttpServletRequest request) {
        if (matchesDocsPath(request.getServletPath())) {
            return true;
        }
        return matchesDocsPath(UrlPathHelper.defaultInstance.getPathWithinApplication(request));
    }

    private static boolean matchesDocsPath(String path) {
        if (path == null) {
            return false;
        }
        for (String docPath : DOC_PATHS) {
            if (path.startsWith(docPath)) {
                return true;
            }
        }
        return false;
    }
}
