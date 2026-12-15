package com.campus.delivery.modules.log.aop;

import com.campus.delivery.common.annotation.OpLog;
import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.log.entity.OperationLog;
import com.campus.delivery.modules.log.service.OperationLogService;
import com.campus.delivery.security.LoginUser;
import com.campus.delivery.security.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.validation.BindingResult;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 操作日志切面。主责：成员4（平台基础）。
 *
 * <p>自动拦截所有控制器的写接口（POST / PUT / DELETE / PATCH），记录：
 * 操作人、角色、模块、操作描述、路径参数、请求参数、IP、耗时、成功与否、traceId。
 *
 * <p>以下情况不记录：
 * <ul>
 *   <li>GET 等读接口；</li>
 *   <li>配置中排除的高频模块（默认 file、chat、cart）；</li>
 *   <li>标注 {@link OpLog#ignore()} 的接口。</li>
 * </ul>
 *
 * <p>日志通过 {@link OperationLogService#recordAsync} 异步落库，任何采集异常都不会影响业务。
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class OperationLogAspect {

    private static final String TRACE_ID_KEY = "traceId";
    private static final int MAX_DETAIL_LENGTH = 4000;
    private static final Set<String> SENSITIVE_KEYWORDS = Set.of(
            "password", "passwd", "pwd", "token", "authorization",
            "secret", "apikey", "accesskey", "credential");

    private final OperationLogService operationLogService;
    private final ObjectMapper objectMapper;

    @Value("${campus.oplog.enabled:true}")
    private boolean enabled;

    @Value("${campus.oplog.exclude-modules:file,chat,cart}")
    private String excludeModules;

    @Around("within(@org.springframework.web.bind.annotation.RestController *)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        if (!enabled) {
            return joinPoint.proceed();
        }

        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        String httpMethod = resolveHttpMethod(method);
        if (httpMethod == null) {
            return joinPoint.proceed();
        }

        Class<?> targetClass = joinPoint.getTarget().getClass();
        OpLog opLog = AnnotatedElementUtils.findMergedAnnotation(method, OpLog.class);
        if (opLog == null) {
            opLog = AnnotatedElementUtils.findMergedAnnotation(targetClass, OpLog.class);
        }
        if (opLog != null && opLog.ignore()) {
            return joinPoint.proceed();
        }

        String module = resolveModule(targetClass, opLog);
        if (isExcluded(module)) {
            return joinPoint.proceed();
        }

        String action = resolveAction(method, opLog);
        String targetId = resolveTargetId(method, joinPoint.getArgs());
        LoginUser user = UserContext.get();
        HttpServletRequest request = currentRequest();
        Object[] args = joinPoint.getArgs();

        long start = System.currentTimeMillis();
        boolean success = true;
        String error = null;
        try {
            Object result = joinPoint.proceed();
            if (result instanceof Result<?> resultBody
                    && resultBody.getCode() != null && resultBody.getCode() != 200) {
                success = false;
                error = resultBody.getMessage();
            }
            return result;
        } catch (Throwable throwable) {
            success = false;
            error = StringUtils.hasText(throwable.getMessage())
                    ? throwable.getMessage()
                    : throwable.getClass().getSimpleName();
            throw throwable;
        } finally {
            int costMs = (int) (System.currentTimeMillis() - start);
            save(module, action, targetId, user, request, httpMethod, signature, args,
                    success, error, costMs);
        }
    }

    private void save(String module, String action, String targetId, LoginUser user,
                      HttpServletRequest request, String httpMethod, MethodSignature signature,
                      Object[] args, boolean success, String error, int costMs) {
        try {
            Map<String, Object> params = buildParams(signature, args);
            String username = user != null ? user.getUsername() : usernameFromParams(params);

            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("username", username);
            detail.put("uri", request == null ? null : request.getRequestURI());
            detail.put("httpMethod", httpMethod);
            detail.put("traceId", MDC.get(TRACE_ID_KEY));
            detail.put("params", params);
            detail.put("success", success);
            if (StringUtils.hasText(error)) {
                detail.put("error", cut(error, 500));
            }

            String detailJson;
            try {
                detailJson = objectMapper.writeValueAsString(detail);
            } catch (Exception e) {
                detailJson = "{\"success\":" + success + ",\"uri\":\""
                        + (request == null ? "" : request.getRequestURI()) + "\"}";
            }

            OperationLog entry = new OperationLog();
            entry.setUserId(user == null ? null : user.getUserId());
            entry.setRole(user == null ? null : user.getRole());
            entry.setModule(module);
            entry.setAction(action);
            entry.setTargetId(targetId);
            entry.setDetail(cut(detailJson, MAX_DETAIL_LENGTH));
            entry.setIp(clientIp(request));
            entry.setCostMs(costMs);
            operationLogService.recordAsync(entry);
        } catch (Exception e) {
            log.warn("操作日志采集失败: module={}, action={}", module, action, e);
        }
    }

    private Map<String, Object> buildParams(MethodSignature signature, Object[] args) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (args == null || args.length == 0) {
            return params;
        }
        String[] names = signature.getParameterNames();
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (shouldSkip(arg)) {
                continue;
            }
            String name = names != null && i < names.length ? names[i] : "arg" + i;
            // 参数名本身命中敏感词时直接打码，覆盖 @RequestParam 形式传入的密码等单值参数
            params.put(name, isSensitive(name) ? "***" : mask(toSerializable(arg)));
        }
        return params;
    }

    private boolean shouldSkip(Object arg) {
        return arg instanceof ServletRequest
                || arg instanceof ServletResponse
                || arg instanceof MultipartFile
                || arg instanceof MultipartFile[]
                || arg instanceof BindingResult
                || arg instanceof byte[];
    }

    private Object toSerializable(Object arg) {
        if (arg == null) {
            return null;
        }
        if (arg instanceof String || arg instanceof Number || arg instanceof Boolean
                || arg instanceof Enum<?>) {
            return arg;
        }
        if (arg instanceof Map<?, ?> || arg instanceof Collection<?>) {
            return arg;
        }
        try {
            return objectMapper.convertValue(arg, Object.class);
        } catch (Exception e) {
            // 避免 POJO.toString() 把密码等敏感字段原样带出来
            return "<" + arg.getClass().getSimpleName() + ">";
        }
    }

    @SuppressWarnings("unchecked")
    private Object mask(Object value) {
        if (value instanceof Map<?, ?> source) {
            Map<String, Object> masked = new LinkedHashMap<>();
            source.forEach((key, item) -> {
                String name = String.valueOf(key);
                masked.put(name, isSensitive(name) ? "***" : mask(item));
            });
            return masked;
        }
        if (value instanceof Collection<?> source) {
            List<Object> masked = new ArrayList<>(source.size());
            source.forEach(item -> masked.add(mask(item)));
            return masked;
        }
        if (value instanceof String text) {
            return text.length() > 500 ? text.substring(0, 500) + "..." : text;
        }
        return value;
    }

    private boolean isSensitive(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        return SENSITIVE_KEYWORDS.stream().anyMatch(lower::contains);
    }

    private String resolveHttpMethod(Method method) {
        if (method.isAnnotationPresent(PostMapping.class)) {
            return "POST";
        }
        if (method.isAnnotationPresent(PutMapping.class)) {
            return "PUT";
        }
        if (method.isAnnotationPresent(DeleteMapping.class)) {
            return "DELETE";
        }
        if (method.isAnnotationPresent(PatchMapping.class)) {
            return "PATCH";
        }
        RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
        if (mapping != null && mapping.method().length > 0) {
            return mapping.method()[0].name();
        }
        return null;
    }

    private String resolveModule(Class<?> targetClass, OpLog opLog) {
        if (opLog != null && StringUtils.hasText(opLog.module())) {
            return opLog.module().trim().toLowerCase(Locale.ROOT);
        }
        String simpleName = targetClass.getSimpleName();
        if (simpleName.endsWith("Controller")) {
            simpleName = simpleName.substring(0, simpleName.length() - "Controller".length());
        }
        return simpleName.toLowerCase(Locale.ROOT);
    }

    private String resolveAction(Method method, OpLog opLog) {
        if (opLog != null && StringUtils.hasText(opLog.action())) {
            return opLog.action().trim();
        }
        Operation operation = method.getAnnotation(Operation.class);
        if (operation != null && StringUtils.hasText(operation.summary())) {
            return operation.summary().trim();
        }
        return method.getName();
    }

    private String resolveTargetId(Method method, Object[] args) {
        Annotation[][] annotations = method.getParameterAnnotations();
        for (int i = 0; i < annotations.length && i < args.length; i++) {
            for (Annotation annotation : annotations[i]) {
                if (annotation instanceof PathVariable && args[i] != null) {
                    return String.valueOf(args[i]);
                }
            }
        }
        return null;
    }

    private boolean isExcluded(String module) {
        if (!StringUtils.hasText(excludeModules)) {
            return false;
        }
        for (String item : excludeModules.split(",")) {
            if (item.trim().equalsIgnoreCase(module)) {
                return true;
            }
        }
        return false;
    }

    private String usernameFromParams(Map<String, Object> params) {
        Object username = params.get("username");
        return username instanceof String text ? text : null;
    }

    private HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest();
        }
        return null;
    }

    private String clientIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String ip = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(ip) && !"unknown".equalsIgnoreCase(ip)) {
            return ip.split(",")[0].trim();
        }
        ip = request.getHeader("X-Real-IP");
        if (StringUtils.hasText(ip) && !"unknown".equalsIgnoreCase(ip)) {
            return ip.trim();
        }
        return request.getRemoteAddr();
    }

    private String cut(String value, int maxLength) {
        if (!StringUtils.hasText(value)) {
            return value;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
