package com.campus.delivery.security;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.common.api.ResultCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 服务端 XSS 入参校验。
 *
 * <p>只管「进站的输入」：query/form 参数，以及 JSON 请求体（读一遍缓存后原样放行，
 * 见 {@link CachedBodyRequest}）。命中脚本标签、javascript: 协议、onxxx= 事件属性时直接 400，
 * 而不是改写用户输入——改写会把「A&B」「<3」这类正常文本弄脏，拒绝则一眼看得出防护生效。
 *
 * <p>SQL 注入不在本类处理：全项目的 SQL 都走 MyBatis 预编译占位符（{@code #{}}），
 * 没有字符串拼接，注入面为零。CSRF 同理：本项目 Token 放请求头、不落 Cookie，无自动携带的凭证。
 *
 * <p>上传接口（multipart/form-data）与超过 1MB 的请求体不检查，避免把二进制当文本读。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class XssFilter extends OncePerRequestFilter {

    /** 脚本标签 / 危险协议 / 事件属性 / data:text/html */
    private static final Pattern XSS_PATTERN = Pattern.compile(
            "(?i)(<\\s*script|<\\s*iframe|<\\s*svg|<\\s*img[^>]*\\son\\w+\\s*="
                    + "|javascript\\s*:|vbscript\\s*:|data\\s*:\\s*text/html"
                    + "|\\son\\w+\\s*=\\s*[\"']?\\s*(alert|confirm|prompt|eval)\\s*\\()");

    private static final int MAX_INSPECT_BYTES = 1024 * 1024;

    private final ObjectMapper objectMapper;

    public XssFilter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!request.getRequestURI().startsWith("/api/")) {
            filterChain.doFilter(request, response);
            return;
        }
        String hit = inspectParameters(request);
        HttpServletRequest target = request;
        if (hit == null) {
            CachedBodyRequest cached = cacheJsonBody(request);
            if (cached != null) {
                target = cached;
                if (XSS_PATTERN.matcher(cached.text()).find()) {
                    hit = "body";
                }
            }
        }
        if (hit != null) {
            log.warn("XSS 拦截: uri={}, 命中={}", request.getRequestURI(), hit);
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            response.setContentType("application/json;charset=UTF-8");
            objectMapper.writeValue(response.getWriter(),
                    Result.fail(ResultCode.PARAM_ERROR.getCode(), "请求参数包含非法脚本内容，已被安全过滤器拦截"));
            return;
        }
        filterChain.doFilter(target, response);
    }

    private String inspectParameters(HttpServletRequest request) {
        for (Map.Entry<String, String[]> entry : request.getParameterMap().entrySet()) {
            for (String value : entry.getValue()) {
                if (value != null && XSS_PATTERN.matcher(value).find()) {
                    return entry.getKey();
                }
            }
        }
        return null;
    }

    /** JSON 请求体缓存成可重复读的副本；multipart 与超大 body 返回 null（原样放行） */
    private CachedBodyRequest cacheJsonBody(HttpServletRequest request) throws IOException {
        String contentType = request.getContentType();
        if (contentType == null || !contentType.toLowerCase().contains("json")) {
            return null;
        }
        if (request.getContentLengthLong() > MAX_INSPECT_BYTES) {
            return null;
        }
        CachedBodyRequest cached = new CachedBodyRequest(request);
        return cached.body.length > MAX_INSPECT_BYTES ? null : cached;
    }

    /** 把请求体读进内存，下游还能正常再读一次 */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request) throws IOException {
            super(request);
            this.body = request.getInputStream().readAllBytes();
        }

        String text() {
            Charset charset = StandardCharsets.UTF_8;
            String encoding = getCharacterEncoding();
            if (encoding != null) {
                try {
                    charset = Charset.forName(encoding);
                } catch (Exception ignored) {
                    // 未知编码按 UTF-8 处理
                }
            }
            return new String(body, charset);
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream buffer = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return buffer.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    // 同步读，不需要异步回调
                }

                @Override
                public int read() {
                    return buffer.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return buffer.read(b, off, len);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
