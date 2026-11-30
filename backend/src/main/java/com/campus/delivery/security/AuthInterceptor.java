package com.campus.delivery.security;

import com.campus.delivery.common.api.ResultCode;
import com.campus.delivery.modules.admin.service.PermissionService;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.user.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Arrays;
import java.util.Set;

/**
 * 统一认证与授权拦截器（对应需求文档 5.6.1 难点一的解决思路）。
 *
 * <p>职责：
 * <ol>
 *   <li>解析请求头中的 JWT，把登录人写入 {@link UserContext}；</li>
 *   <li>默认要求登录（公开接口在 {@code WebMvcConfig} 的放行白名单中排除）；</li>
 *   <li>校验 {@link RequiresRole} 注解声明的角色，实现接口级权限控制。</li>
 * </ol>
 *
 * <p>数据行级隔离（商户只能看本店数据、骑手只能看自己的订单）由各业务 Service
 * 基于 {@code UserContext} 拼接查询条件实现，见 docs/02-四人分工与模块归属.md。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    private final JwtUtils jwtUtils;
    private final AuthService authService;
    private final PermissionService permissionService;

    @Value("${campus.jwt.header:Authorization}")
    private String tokenHeader;

    @Value("${campus.jwt.prefix:Bearer }")
    private String tokenPrefix;

    /**
     * 「仅 GET 公开」的路径。
     *
     * <p>为什么需要这个：{@code WebMvcConfig#PUBLIC_PATHS} 用的是
     * {@code excludePathPatterns}，只能按路径排除、无法区分 HTTP 方法。
     * 像 {@code /reviews} 这种「列表公开、提交要登录」的接口，
     * 如果整体放进白名单，POST 也会跳过鉴权，控制器里的
     * {@code UserContext.getUserId()} 就会抛 401（学生提交评价一直失败的原因）。
     *
     * <p>所以这类路径不进白名单，改为在这里按方法放行。
     */
    private static final Set<String> PUBLIC_GET_PATHS = Set.of("/reviews");

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 跨域预检请求直接放行
        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }
        // 非 Controller 方法（静态资源等）不校验
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        // 只读接口（GET）对这批路径免登录
        if (HttpMethod.GET.matches(request.getMethod())
                && PUBLIC_GET_PATHS.contains(request.getRequestURI().replaceFirst(
                        request.getContextPath(), ""))) {
            return true;
        }

        LoginUser loginUser = resolveLoginUser(request);
        if (loginUser != null) {
            UserContext.set(loginUser);
        }

        // 接口级权限校验（@RequiresPerm）：角色授权矩阵决定能不能做这个动作
        checkPermission(handlerMethod, loginUser, request);

        RequiresRole requiresRole = resolveRequiresRole(handlerMethod);
        if (requiresRole == null) {
            // 未标注注解：只要求登录
            if (loginUser == null) {
                throw new BusinessException(ResultCode.UNAUTHORIZED);
            }
            return true;
        }

        if (loginUser == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED);
        }
        // 以「端」为准：新角色挂靠到某个端后即可通过该端的角色校验
        String portal = loginUser.getPortal();
        String currentPortal = (portal != null && !portal.isBlank()) ? portal : loginUser.getRole();
        boolean allowed = Arrays.stream(requiresRole.value())
                .anyMatch(code -> code.equalsIgnoreCase(currentPortal));
        if (!allowed) {
            log.warn("越权访问被拒绝: uri={}, role={}, need={}",
                    request.getRequestURI(), loginUser.getRole(), Arrays.toString(requiresRole.value()));
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                               Object handler, Exception ex) {
        // 必须清理，避免线程复用导致的身份串号
        UserContext.clear();
    }

    private LoginUser resolveLoginUser(HttpServletRequest request) {
        String token = request.getHeader(tokenHeader);
        if (!StringUtils.hasText(token)) {
            return null;
        }
        if (StringUtils.hasText(tokenPrefix) && token.startsWith(tokenPrefix.trim())) {
            token = token.substring(tokenPrefix.trim().length()).trim();
        }
        // 已退出登录的 Token 立即失效（黑名单存于 Redis，TTL 与 Token 剩余有效期一致）
        if (authService.isTokenBlacklisted(token)) {
            log.debug("Token 已在黑名单中，拒绝访问: uri={}", request.getRequestURI());
            return null;
        }
        return jwtUtils.parseToken(token);
    }

    private RequiresRole resolveRequiresRole(HandlerMethod handlerMethod) {
        RequiresRole annotation = handlerMethod.getMethodAnnotation(RequiresRole.class);
        if (annotation != null) {
            return annotation;
        }
        return handlerMethod.getBeanType().getAnnotation(RequiresRole.class);
    }

    /**
     * 接口级权限校验：{@link RequiresPerm} 声明了权限码时，要求当前角色在
     * {@code sys_role_permission} 中被授予其中任意一个（ADMIN 的 admin:all 通配）。
     *
     * <p>为什么放在角色校验之前：权限码比角色更细。超管在管理端把某个角色的
     * {@code dish:write} 关掉，商户下一次请求就该被挡住，而不需要重启服务
     * （权限集合缓存在 Redis，管理端保存时会主动失效）。
     *
     * <p>没有注解的接口不受影响，仍然只要求登录。
     */
    private void checkPermission(HandlerMethod handlerMethod, LoginUser loginUser,
                                 HttpServletRequest request) {
        RequiresPerm requiresPerm = resolveRequiresPerm(handlerMethod);
        if (requiresPerm == null) {
            return;
        }
        if (loginUser == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED);
        }
        if (!permissionService.hasPerm(loginUser.getUserId(), loginUser.getRole(), requiresPerm.value())) {
            log.warn("权限不足被拒绝: uri={}, user={}, role={}, need={}",
                    request.getRequestURI(), loginUser.getUsername(), loginUser.getRole(),
                    Arrays.toString(requiresPerm.value()));
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
    }

    private RequiresPerm resolveRequiresPerm(HandlerMethod handlerMethod) {
        RequiresPerm annotation = handlerMethod.getMethodAnnotation(RequiresPerm.class);
        if (annotation != null) {
            return annotation;
        }
        return handlerMethod.getBeanType().getAnnotation(RequiresPerm.class);
    }
}
