package com.library.filter;

import com.library.support.TestDbInitializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.lang.reflect.Field;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 接口文档面过滤器真实 HTTP 回归（嵌入式 Tomcat 随机端口）。
 *
 * 背景：过滤器此前用未解码的 request.getRequestURI() 做前缀匹配，Tomcat 在映射前会解码 %XX
 * 并归一化路径，/%64oc.html 等编码变体不命中前缀判断却仍被映射到 /doc.html 等文档资源。
 * MockMvc / MockHttpServletRequest 不经过容器的解码与归一化，无法复现该绕过，
 * 因此这里启动真实嵌入 Tomcat，用 HttpClient 发送保留 %XX 的原始路径验证。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.api-docs.enabled=false")
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDbInitializer.class)
@DisplayName("接口文档访问过滤（真实 HTTP：编码与归一化路径不可绕过）")
class ApiDocsAccessFilterIntegrationTest {

    private static final String DOCS_404_BODY = "{\"code\":404,\"msg\":\"接口不存在\"}";

    @LocalServerPort
    private int port;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /** 直接用字符串拼出 URI，保留原始路径中的 %XX，不让客户端预先解码。 */
    private HttpResponse<String> getRaw(String rawPath) throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + port + rawPath);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .GET()
                .timeout(Duration.ofSeconds(10))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private void assertDocsNotFound(String rawPath) throws Exception {
        HttpResponse<String> response = getRaw(rawPath);
        assertEquals(404, response.statusCode(),
                rawPath + " 应被文档过滤器拦截为 404，实际 " + response.statusCode() + "，响应体：" + response.body());
        assertEquals(DOCS_404_BODY, response.body(), rawPath + " 应返回原样的 404 统一响应体");
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        assertTrue(contentType.toLowerCase().startsWith("application/json"),
                rawPath + " 响应应为 application/json，实际：" + contentType);
    }

    @Test
    @DisplayName("/doc.html 及其 %XX 编码路径均返回 404")
    void docHtmlPlainAndEncodedAreRejected() throws Exception {
        assertDocsNotFound("/doc.html");
        assertDocsNotFound("/%64oc.html");
        assertDocsNotFound("/%64%6F%63%2Ehtml");
    }

    @Test
    @DisplayName("重复斜杠、./、../、路径参数等 Tomcat 归一化形态均返回 404")
    void normalizedPathVariantsAreRejected() throws Exception {
        assertDocsNotFound("//doc.html");
        assertDocsNotFound("/./doc.html");
        assertDocsNotFound("/anything/../doc.html");
        assertDocsNotFound("/doc.html;v=1");
    }

    @Test
    @DisplayName("/v3/api-docs 及其编码路径均返回 404")
    void openApiDocsPlainAndEncodedAreRejected() throws Exception {
        assertDocsNotFound("/v3/api-docs");
        assertDocsNotFound("/%76%33/api-docs");
        assertDocsNotFound("/v3/api-docs/swagger-config");
    }

    @Test
    @DisplayName("/webjars 明文、编码路径及依赖内真实静态资源均返回 404")
    void webjarsPlainAndEncodedAreRejected() throws Exception {
        assertDocsNotFound("/webjars/jquery/jquery.min.js");
        assertDocsNotFound("/%77ebjars/jquery/jquery.min.js");
        // knife4j-openapi3-ui 依赖内真实存在的资源：修复前其编码变体经 Tomcat 解码后会返回 200
        assertDocsNotFound("/webjars/knife4j/5/_next/static/chunks/app/doc/page-3dac03f9679cc7d3.js");
        assertDocsNotFound("/%77ebjars/knife4j/5/_next/static/chunks/app/doc/page-3dac03f9679cc7d3.js");
    }

    @Test
    @DisplayName("普通业务路径不回归：/books 仍进入业务链而不是文档 404")
    void normalBusinessPathIsNotBlocked() throws Exception {
        HttpResponse<String> response = getRaw("/books");
        assertTrue(Set.of(200, 401, 403).contains(response.statusCode()),
                "GET /books 不应被文档过滤器拦截，实际状态码：" + response.statusCode() + "，响应体：" + response.body());
        assertNotEquals(DOCS_404_BODY, response.body(), "GET /books 不应返回文档过滤器的 404 响应体");
    }

    @Test
    @DisplayName("app.api-docs.enabled=true 时文档路径完全放行到后续过滤链")
    void enabledTrueLetsDocsRequestsThrough() throws Exception {
        ApiDocsAccessFilter filter = new ApiDocsAccessFilter();
        Field enabledField = ApiDocsAccessFilter.class.getDeclaredField("enabled");
        enabledField.setAccessible(true);
        enabledField.setBoolean(filter, true);

        String[] uris = {"/doc.html", "/%64oc.html", "/v3/api-docs", "/webjars/jquery/jquery.min.js"};
        for (String uri : uris) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
            request.setServletPath(uri);
            MockHttpServletResponse response = new MockHttpServletResponse();
            AtomicBoolean chained = new AtomicBoolean(false);
            filter.doFilter(request, response, (servletRequest, servletResponse) -> chained.set(true));
            assertTrue(chained.get(), uri + " 在 enabled=true 时应放行到后续过滤链");
            assertEquals(200, response.getStatus(), uri + " 不应写出 404 状态");
            assertEquals("", response.getContentAsString(), uri + " 不应写出 404 响应体");
        }
    }
}
