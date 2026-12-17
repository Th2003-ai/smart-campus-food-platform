package com.campus.delivery.security;

import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.admin.service.GroupPermissionService;
import com.campus.delivery.modules.admin.service.PermissionService;
import com.campus.delivery.modules.user.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.method.HandlerMethod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AuthInterceptor 单元测试：登录态解析、黑名单、角色与权限注解、越权拦截。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuthInterceptorTest {

    @Mock private JwtUtils jwtUtils;
    @Mock private AuthService authService;
    @Mock private PermissionService permissionService;
    @Mock private GroupPermissionService groupPermissionService;

    @InjectMocks private AuthInterceptor interceptor;

    private HandlerMethod handler;
    private HttpServletResponse response;

    @BeforeEach
    void setUp() throws Exception {
        ReflectionTestUtils.setField(interceptor, "tokenHeader", "Authorization");
        ReflectionTestUtils.setField(interceptor, "tokenPrefix", "Bearer ");
        handler = mock(HandlerMethod.class);
        when(handler.getMethod()).thenReturn(Object.class.getMethod("toString"));
        when(handler.getMethodAnnotation(RequiresRole.class)).thenReturn(null);
        when(handler.getMethodAnnotation(RequiresPerm.class)).thenReturn(null);
        when(handler.getBeanType()).thenReturn((Class) EmptyController.class);
        response = mock(HttpServletResponse.class);
        // 用户组权限（默认拒绝）：默认全放行，个别用例再覆盖为 false
        when(groupPermissionService.isAdmin(anyString())).thenReturn(false);
        when(groupPermissionService.hasPriv(anyString(), anyString(), anyString(), anyString())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    // ------------------------------------------------------------------
    // 放行规则
    // ------------------------------------------------------------------

    @Test
    @DisplayName("OPTIONS 预检请求直接放行")
    void preflight_passes() {
        assertThat(interceptor.preHandle(request("OPTIONS", "/orders"), response, handler)).isTrue();
    }

    @Test
    @DisplayName("非 Controller 方法（静态资源）不校验")
    void nonHandlerMethod_passes() {
        assertThat(interceptor.preHandle(request("GET", "/static/a.png"), response, new Object())).isTrue();
    }

    @Test
    @DisplayName("GET /reviews 公开可读；POST /reviews 仍需登录")
    void publicGetReviews_onlyGet() {
        assertThat(interceptor.preHandle(request("GET", "/reviews"), response, handler)).isTrue();

        assertThatThrownBy(() -> interceptor.preHandle(request("POST", "/reviews"), response, handler))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(401);
    }

    @Test
    @DisplayName("带 context-path 的公开 GET 路径同样放行")
    void publicGetReviews_withContextPath() {
        HttpServletRequest request = request("GET", "/api/reviews");
        when(request.getContextPath()).thenReturn("/api");

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
    }

    // ------------------------------------------------------------------
    // 登录态
    // ------------------------------------------------------------------

    @Test
    @DisplayName("未登录访问受保护接口：返回 401")
    void noToken_unauthorized() {
        assertThatThrownBy(() -> interceptor.preHandle(request("GET", "/orders"), response, handler))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(401);
    }

    @Test
    @DisplayName("合法 Token：写入 UserContext，请求结束清理 ThreadLocal")
    void validToken_setsAndClearsContext() {
        HttpServletRequest request = request("GET", "/orders");
        when(request.getHeader("Authorization")).thenReturn("Bearer token-1");
        LoginUser user = loginUser("u1", "STUDENT", "STUDENT");
        when(authService.isTokenBlacklisted("token-1")).thenReturn(false);
        when(jwtUtils.parseToken("token-1")).thenReturn(user);

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
        assertThat(UserContext.get()).isSameAs(user);

        interceptor.afterCompletion(request, response, handler, null);
        assertThat(UserContext.get()).isNull();
    }

    @Test
    @DisplayName("已退出登录（黑名单）Token：按未登录处理")
    void blacklistedToken_unauthorized() {
        HttpServletRequest request = request("GET", "/orders");
        when(request.getHeader("Authorization")).thenReturn("Bearer dead-token");
        when(authService.isTokenBlacklisted("dead-token")).thenReturn(true);

        assertThatThrownBy(() -> interceptor.preHandle(request, response, handler))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(401);
        verify(jwtUtils, never()).parseToken(anyString());
    }

    @Test
    @DisplayName("不带 Bearer 前缀的 Token 也能解析")
    void tokenWithoutPrefix_parsed() {
        HttpServletRequest request = request("GET", "/orders");
        when(request.getHeader("Authorization")).thenReturn("raw-token");
        when(jwtUtils.parseToken("raw-token")).thenReturn(loginUser("u1", "STUDENT", "STUDENT"));

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
    }

    @Test
    @DisplayName("自定义 Token 前缀生效")
    void customTokenPrefix() {
        ReflectionTestUtils.setField(interceptor, "tokenPrefix", "Token ");
        HttpServletRequest request = request("GET", "/orders");
        when(request.getHeader("Authorization")).thenReturn("Token abc");
        when(jwtUtils.parseToken("abc")).thenReturn(loginUser("u1", "STUDENT", "STUDENT"));

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
        verify(jwtUtils).parseToken("abc");
    }

    @Test
    @DisplayName("Token 解析失败（伪造/过期）：返回 401")
    void invalidToken_unauthorized() {
        HttpServletRequest request = request("GET", "/orders");
        when(request.getHeader("Authorization")).thenReturn("Bearer bad");
        when(jwtUtils.parseToken("bad")).thenReturn(null);

        assertThatThrownBy(() -> interceptor.preHandle(request, response, handler))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(401);
    }

    // ------------------------------------------------------------------
    // 角色
    // ------------------------------------------------------------------

    @Test
    @DisplayName("角色匹配：放行")
    void requiresRole_allowed() {
        stubRole("MERCHANT");
        HttpServletRequest request = request("GET", "/merchant/orders");
        when(request.getHeader("Authorization")).thenReturn("Bearer t");
        when(jwtUtils.parseToken("t")).thenReturn(loginUser("u1", "MERCHANT", "MERCHANT"));

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
    }

    @Test
    @DisplayName("越权访问：学生访问商户接口返回 403")
    void requiresRole_forbidden() {
        stubRole("MERCHANT");
        HttpServletRequest request = request("GET", "/merchant/orders");
        when(request.getHeader("Authorization")).thenReturn("Bearer t");
        when(jwtUtils.parseToken("t")).thenReturn(loginUser("stu", "STUDENT", "STUDENT"));

        assertThatThrownBy(() -> interceptor.preHandle(request, response, handler))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(403);
    }

    @Test
    @DisplayName("未登录访问带角色注解的接口：返回 401")
    void requiresRole_noLogin() {
        stubRole("ADMIN");

        assertThatThrownBy(() -> interceptor.preHandle(request("GET", "/admin/x"), response, handler))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(401);
    }

    @Test
    @DisplayName("角色注解按「端」判断：portal 决定可访问入口")
    void requiresRole_usesPortal() {
        stubRole("RIDER");
        HttpServletRequest request = request("GET", "/rider/x");
        when(request.getHeader("Authorization")).thenReturn("Bearer t");
        when(jwtUtils.parseToken("t")).thenReturn(loginUser("u1", "RIDER", "RIDER"));

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
    }

    @Test
    @DisplayName("portal 为空时退回角色编码判断")
    void requiresRole_portalBlank_fallsBackToRole() {
        stubRole("MERCHANT");
        HttpServletRequest request = request("GET", "/merchant/x");
        when(request.getHeader("Authorization")).thenReturn("Bearer t");
        when(jwtUtils.parseToken("t")).thenReturn(loginUser("u1", "MERCHANT", null));

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
    }

    @Test
    @DisplayName("类级 @RequiresRole 同样生效")
    void requiresRole_onClass() {
        when(handler.getBeanType()).thenReturn((Class) AdminController.class);
        HttpServletRequest request = request("GET", "/admin/x");
        when(request.getHeader("Authorization")).thenReturn("Bearer t");
        when(jwtUtils.parseToken("t")).thenReturn(loginUser("u1", "ADMIN", "ADMIN"));

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
    }

    // ------------------------------------------------------------------
    // 权限码
    // ------------------------------------------------------------------

    @Test
    @DisplayName("拥有权限码：放行")
    void requiresPerm_allowed() {
        stubPerm("dish:write");
        HttpServletRequest request = request("POST", "/merchant/dish");
        when(request.getHeader("Authorization")).thenReturn("Bearer t");
        LoginUser user = loginUser("u1", "MERCHANT", "MERCHANT");
        when(jwtUtils.parseToken("t")).thenReturn(user);
        when(permissionService.hasPerm("u1", "MERCHANT", new String[]{"dish:write"})).thenReturn(true);

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
    }

    @Test
    @DisplayName("缺少权限码：返回 403")
    void requiresPerm_forbidden() {
        stubPerm("dish:write");
        HttpServletRequest request = request("POST", "/merchant/dish");
        when(request.getHeader("Authorization")).thenReturn("Bearer t");
        when(jwtUtils.parseToken("t")).thenReturn(loginUser("u1", "MERCHANT", "MERCHANT"));
        when(permissionService.hasPerm(anyString(), anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(false);
        when(groupPermissionService.hasPriv(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(false);

        assertThatThrownBy(() -> interceptor.preHandle(request, response, handler))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(403);
    }

    @Test
    @DisplayName("未登录访问带权限码的接口：返回 401")
    void requiresPerm_noLogin() {
        stubPerm("dish:write");

        assertThatThrownBy(() -> interceptor.preHandle(request("POST", "/merchant/dish"), response, handler))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(401);
    }

    @Test
    @DisplayName("类级 @RequiresPerm 同样生效")
    void requiresPerm_onClass() {
        when(handler.getBeanType()).thenReturn((Class) DishController.class);
        HttpServletRequest request = request("POST", "/merchant/dish");
        when(request.getHeader("Authorization")).thenReturn("Bearer t");
        when(jwtUtils.parseToken("t")).thenReturn(loginUser("u1", "MERCHANT", "MERCHANT"));
        when(permissionService.hasPerm(eq("u1"), eq("MERCHANT"),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);

        assertThat(interceptor.preHandle(request, response, handler)).isTrue();
    }

    @Test
    @DisplayName("权限通过但角色不符：仍被角色校验拦截")
    void permPassesButRoleFails() {
        stubPerm("order:read");
        stubRole("MERCHANT");
        HttpServletRequest request = request("POST", "/merchant/order");
        when(request.getHeader("Authorization")).thenReturn("Bearer t");
        when(jwtUtils.parseToken("t")).thenReturn(loginUser("stu", "STUDENT", "STUDENT"));
        when(permissionService.hasPerm(eq("stu"), eq("STUDENT"),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);

        assertThatThrownBy(() -> interceptor.preHandle(request, response, handler))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(403);
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private void stubRole(String... values) {
        RequiresRole annotation = mock(RequiresRole.class);
        when(annotation.value()).thenReturn(values);
        when(handler.getMethodAnnotation(RequiresRole.class)).thenReturn(annotation);
    }

    private void stubPerm(String... values) {
        RequiresPerm annotation = mock(RequiresPerm.class);
        when(annotation.value()).thenReturn(values);
        when(handler.getMethodAnnotation(RequiresPerm.class)).thenReturn(annotation);
    }

    private HttpServletRequest request(String method, String uri) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn(method);
        when(request.getRequestURI()).thenReturn(uri);
        when(request.getContextPath()).thenReturn("");
        return request;
    }

    private LoginUser loginUser(String userId, String role, String portal) {
        return new LoginUser(userId, userId, role, portal, userId);
    }

    static class EmptyController {
    }

    @RequiresRole({"ADMIN"})
    static class AdminController {
    }

    @RequiresPerm({"dish:write"})
    static class DishController {
    }
}