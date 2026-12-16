package com.campus.delivery.security;

import com.campus.delivery.common.api.ResultCode;
import com.campus.delivery.modules.admin.service.GroupPermissionService;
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
 *   <li>先按「端」校验 {@link RequiresRole}，再按「模块-方法」校验用户组权限。</li>
 * </ol>
 *
 * <p>数据行级隔离（商户只能看本店数据、骑手只能看自己的订单）由各业务 Service
 * 基于 {@code UserContext} 拼接查询条件实现，见 docs/02-四人分工与模块归属.md。
 */
// =====================================================================
// 【权限第一站】统一拦截器 = 门口保安。老师问“权限怎么实现”，先讲这个文件：
// 每个请求进 Controller 之前，都要走 preHandle() 里的“六道关卡”，从上往下顺序判断。
// 三个词先记住：return true = 放行；401 = 没登录；403 = 登录了但没权限。
// =====================================================================
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    private final JwtUtils jwtUtils;
    private final AuthService authService;
    private final GroupPermissionService groupPermissionService;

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

    /**
     * 「登录即可、不查用户组权限」的路径。
     *
     * <p>动态菜单接口 {@code /auth/menus} 是每端登录后就要调的入口，
     * 它返回的就是当前角色能看哪些菜单。如果它也走 default-deny 的组权限
     * （{@code auth.menus}），任何没被显式勾选的角色一登录就先吃 403，
     * 前端只能弹「没有权限」并退回本地菜单——鸡生蛋问题。
     * 语义上「看自己的菜单 / 退出登录」也不需要单独授权，只要求已登录。
     */
    private static final Set<String> LOGIN_ONLY_PATHS = Set.of("/auth/menus", "/auth/logout");

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 【第1关】跨域预检放行：浏览器正式发请求前会先发一个 OPTIONS 试探，不带业务数据，直接放行
        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }
        // 【第2关】非 Controller 放行：只拦“要进 Controller 办事”的请求；图片/js/css 等静态文件不经过 Controller，直接放行
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        // 【第3关】公开只读接口放行：必须同时满足“是 GET（只看）”且“路径在公开名单 /reviews 里”，看评价免登录、提交评价仍要登录
        if (HttpMethod.GET.matches(request.getMethod())
                && PUBLIC_GET_PATHS.contains(request.getRequestURI().replaceFirst(
                        request.getContextPath(), ""))) {
            return true;
        }

        // 【第4关】认出你是谁：解析工牌 token 拿到登录人，再贴进 UserContext 便签（具体步骤见 resolveLoginUser）
        LoginUser loginUser = resolveLoginUser(request);
        if (loginUser != null) {
            UserContext.set(loginUser);
        }

        // 【第5关】按“端”校验（学生端/商户端/骑手端/管理端），防止跨端；通过后第6关再做细粒度的用户组校验
        RequiresRole requiresRole = resolveRequiresRole(handlerMethod);
        if (requiresRole != null) {
            if (loginUser == null) {
                throw new BusinessException(ResultCode.UNAUTHORIZED); // 401：没登录
            }
            // 取当前用户所属的“端”，没配端就用角色兜底
            String portal = loginUser.getPortal();
            String currentPortal = (portal != null && !portal.isBlank()) ? portal : loginUser.getRole();
            // 拿注解允许的端列表跟当前端逐个比对，有一个匹配就放行
            boolean allowed = Arrays.stream(requiresRole.value())
                    .anyMatch(code -> code.equalsIgnoreCase(currentPortal));
            if (!allowed) {
                log.warn("越权访问被拒绝: uri={}, role={}, need={}",
                        request.getRequestURI(), loginUser.getRole(), Arrays.toString(requiresRole.value()));
                throw new BusinessException(ResultCode.FORBIDDEN); // 403：登录了但不是这个端的人
            }
        } else if (loginUser == null) {
            // 接口没标端注解：只要求登录，没登录就 401
            throw new BusinessException(ResultCode.UNAUTHORIZED);
        }

        // 【第5.5关】登录即可的接口（取自己的菜单、退出登录）：不再按用户组 default-deny 校验，
        // 否则新角色/新组没勾 auth.menus 时，一登录就 403、菜单永远出不来
        if (loginUser != null && LOGIN_ONLY_PATHS.contains(
                request.getRequestURI().replaceFirst(request.getContextPath(), ""))) {
            return true;
        }

        // 【第6关】用户组权限（禅道模式）：模块.方法，默认拒绝、ADMIN 绕过，具体逻辑见 checkEndpointPriv
        checkEndpointPriv(handlerMethod, loginUser, request);
        return true; // 六关全过，放行进入 Controller
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                               Object handler, Exception ex) {
        // 必须清理，避免线程复用导致的身份串号
        UserContext.clear();
    }

    private LoginUser resolveLoginUser(HttpServletRequest request) {
        // 步骤1：从请求头取出工牌 token
        String token = request.getHeader(tokenHeader);
        if (!StringUtils.hasText(token)) {
            return null; // 没带工牌 = 没登录
        }
        // 步骤2：剥掉固定前缀 “Bearer ”，真正的工牌是后面那串
        if (StringUtils.hasText(tokenPrefix) && token.startsWith(tokenPrefix.trim())) {
            token = token.substring(tokenPrefix.trim().length()).trim();
        }
        // 步骤3：查 Redis 黑名单——点过退出登录后工牌会进黑名单，命中即作废，哪怕工牌本身还没过期
        if (authService.isTokenBlacklisted(token)) {
            log.debug("Token 已在黑名单中，拒绝访问: uri={}", request.getRequestURI());
            return null;
        }
        // 步骤4：解析工牌，读出用户id、角色等信息，得到登录人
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
     * 用户组权限校验（禅道模式）。
     *
     * <p>权限项 = {@code 模块.方法}：模块取控制器类名去掉 Controller 后缀（小写），
     * 方法取 handler 的 Java 方法名。用户可属多个组，权限取并集；
     * <b>默认拒绝</b>——组里没勾这个接口就 403，ADMIN 直接绕过。
     *
     * <p>权限集合缓存在 Redis（{@code auth:gpriv:{userId}}，30 分钟），
     * 管理端保存时主动失效，所以关掉一个接口下一个请求就生效，不用重启。
     *
     * <p>原来的 {@code @RequiresPerm} 权限码不再参与运行时判定，只作为文档标注保留。
     */
    private void checkEndpointPriv(HandlerMethod handlerMethod, LoginUser loginUser,
                                   HttpServletRequest request) {
        if (loginUser == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED); // 401：没登录
        }
        // ADMIN 绕过：管理员拥有一切，直接 return，不再往下查
        if (groupPermissionService.isAdmin(loginUser.getRole())) {
            return;
        }
        // 拼权限项：模块 = 控制器类名去掉 Controller 再小写；方法 = Java 方法名，合起来如 merchantdish.save
        String module = EndpointRegistry.moduleOf(handlerMethod);
        String method = handlerMethod.getMethod().getName();
        // 查该用户“所有组的权限并集”里有没有这个 模块.方法；没有就 403（默认拒绝）
        if (!groupPermissionService.hasPriv(loginUser.getUserId(), loginUser.getRole(), module, method)) {
            log.warn("用户组权限不足: uri={}, role={}, need={}.{}"
                            + "（若刚改过用户组/权限，请清理 Redis 的 auth:gpriv:* 或重启后端）",
                    request.getRequestURI(), loginUser.getRole(), module, method);
            throw new BusinessException(ResultCode.FORBIDDEN); // 403：组里没勾这个接口
        }
    }
}
