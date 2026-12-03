package com.campus.delivery.modules.log.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.delivery.modules.log.entity.OperationLog;
import com.campus.delivery.modules.log.mapper.OperationLogMapper;
import com.campus.delivery.security.LoginUser;
import com.campus.delivery.security.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;

/**
 * 操作日志写入与查询。
 *
 * <p>写入必须无副作用：日志失败只告警，不能让被切面的业务接口失败。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OperationLogService {

    private static final int DETAIL_MAX = 1000;

    private final OperationLogMapper mapper;
    private final ObjectMapper objectMapper;

    public void save(String module, String action, String targetId, Object[] args,
                     int costMs, boolean success, String error) {
        try {
            OperationLog entity = new OperationLog();
            LoginUser user = UserContext.get();
            if (user != null) {
                entity.setUserId(user.getUserId());
                entity.setRole(user.getRole());
            }
            entity.setModule(module);
            entity.setAction(action);
            entity.setTargetId(targetId);
            entity.setCostMs(costMs);
            entity.setIp(clientIp());
            entity.setCreateTime(LocalDateTime.now());
            entity.setDetail(describe(args, success, error));
            mapper.insert(entity);
        } catch (Exception e) {
            log.warn("【操作日志】写入失败（不影响业务）: module={}, action={}, err={}", module, action, e.getMessage());
        }
    }

    public Page<OperationLog> page(int pageNum, int pageSize, String module) {
        return mapper.selectPage(new Page<>(Math.max(1, pageNum), Math.max(1, Math.min(pageSize, 200))),
                new LambdaQueryWrapper<OperationLog>()
                        .eq(module != null && !module.isBlank(), OperationLog::getModule, module)
                        .orderByDesc(OperationLog::getCreateTime));
    }

    private String describe(Object[] args, boolean success, String error) {
        String json;
        try {
            json = objectMapper.writeValueAsString(args);
        } catch (Exception e) {
            json = String.valueOf((Object) args);
        }
        String detail = (success ? "ok | " : "fail: " + error + " | ") + json;
        return detail.length() > DETAIL_MAX ? detail.substring(0, DETAIL_MAX) + "..." : detail;
    }

    private String clientIp() {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return null;
        }
        HttpServletRequest req = attrs.getRequest();
        String forwarded = req.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return req.getRemoteAddr();
    }
}
