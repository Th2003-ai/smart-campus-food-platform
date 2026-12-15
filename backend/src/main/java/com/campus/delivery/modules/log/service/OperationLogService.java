package com.campus.delivery.modules.log.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.delivery.common.api.PageResult;
import com.campus.delivery.modules.log.dto.OperationLogView;
import com.campus.delivery.modules.log.entity.OperationLog;
import com.campus.delivery.modules.log.mapper.OperationLogMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 操作日志服务。主责：成员4（平台基础）。
 *
 * <p>写入使用 {@link Async}，日志落库失败不会影响业务请求；
 * 查询与清理只对管理端开放。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OperationLogService {

    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_PAGE_SIZE = 200;

    private final OperationLogMapper operationLogMapper;
    private final ObjectMapper objectMapper;

    @Value("${campus.oplog.retention-days:30}")
    private int retentionDays;

    /**
     * 异步写入操作日志。
     *
     * <p>所有异常都在这里吞掉并打 warn：审计失败不应让用户的操作失败。
     */
    @Async
    public void recordAsync(OperationLog entry) {
        try {
            if (entry.getCreateTime() == null) {
                entry.setCreateTime(LocalDateTime.now());
            }
            entry.setUserId(cut(entry.getUserId(), 32));
            entry.setRole(cut(entry.getRole(), 20));
            entry.setModule(cut(entry.getModule(), 50));
            entry.setAction(cut(entry.getAction(), 100));
            entry.setTargetId(cut(entry.getTargetId(), 32));
            entry.setIp(cut(entry.getIp(), 64));
            entry.setDetail(cut(entry.getDetail(), 4000));
            operationLogMapper.insert(entry);
        } catch (Exception e) {
            log.warn("操作日志写入失败: module={}, action={}", entry.getModule(), entry.getAction(), e);
        }
    }

    /** 分页查询，按操作时间倒序 */
    public PageResult<OperationLogView> page(long pageNum, long pageSize,
                                             String userId, String module, String keyword,
                                             LocalDateTime startTime, LocalDateTime endTime) {
        long current = Math.max(pageNum, 1);
        long size = Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE);

        LambdaQueryWrapper<OperationLog> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(StringUtils.hasText(userId), OperationLog::getUserId, userId)
                .eq(StringUtils.hasText(module), OperationLog::getModule, module)
                .ge(startTime != null, OperationLog::getCreateTime, startTime)
                .le(endTime != null, OperationLog::getCreateTime, endTime)
                .and(StringUtils.hasText(keyword), w -> w
                        .like(OperationLog::getAction, keyword)
                        .or().like(OperationLog::getTargetId, keyword)
                        .or().like(OperationLog::getDetail, keyword))
                .orderByDesc(OperationLog::getCreateTime);

        Page<OperationLog> page = operationLogMapper.selectPage(Page.of(current, size), wrapper);
        List<OperationLogView> list = page.getRecords().stream()
                .map(this::toView)
                .toList();
        return PageResult.of(page.getTotal(), page.getCurrent(), page.getSize(), list);
    }

    /** 日志中出现过的模块，供前端筛选项使用 */
    public List<String> modules() {
        LambdaQueryWrapper<OperationLog> wrapper = new LambdaQueryWrapper<>();
        wrapper.select(OperationLog::getModule)
                .groupBy(OperationLog::getModule)
                .orderByAsc(OperationLog::getModule);
        return operationLogMapper.selectList(wrapper).stream()
                .map(OperationLog::getModule)
                .filter(StringUtils::hasText)
                .toList();
    }

    /** 单条详情 */
    public OperationLogView detail(String id) {
        OperationLog entry = operationLogMapper.selectById(id);
        return entry == null ? null : toView(entry);
    }

    /** 清理指定天数之前的日志，返回删除条数；最少保留 7 天，分批删除避免长时间锁表 */
    public int cleanBefore(int beforeDays) {
        int days = Math.max(beforeDays, 7);
        LocalDateTime deadline = LocalDateTime.now().minusDays(days);
        int total = 0;
        while (true) {
            LambdaQueryWrapper<OperationLog> wrapper = new LambdaQueryWrapper<>();
            wrapper.lt(OperationLog::getCreateTime, deadline).last("LIMIT 1000");
            int deleted = operationLogMapper.delete(wrapper);
            total += deleted;
            if (deleted < 1000) {
                return total;
            }
        }
    }

    /** 每天凌晨自动清理过期日志，不再依赖管理员手动点击 */
    @Scheduled(cron = "0 30 3 * * ?")
    public void autoClean() {
        try {
            int deleted = cleanBefore(retentionDays);
            if (deleted > 0) {
                log.info("操作日志定时清理完成，删除 {} 条，保留 {} 天", deleted, retentionDays);
            }
        } catch (Exception e) {
            log.warn("操作日志定时清理失败", e);
        }
    }

    private OperationLogView toView(OperationLog entry) {
        OperationLogView view = new OperationLogView();
        view.setId(entry.getId());
        view.setUserId(entry.getUserId());
        view.setRole(entry.getRole());
        view.setModule(entry.getModule());
        view.setAction(entry.getAction());
        view.setTargetId(entry.getTargetId());
        view.setIp(entry.getIp());
        view.setCostMs(entry.getCostMs());
        view.setCreateTime(entry.getCreateTime() == null ? null : entry.getCreateTime().format(TIME_FORMATTER));
        view.setDetail(entry.getDetail());
        view.setSuccess(Boolean.TRUE);

        if (StringUtils.hasText(entry.getDetail())) {
            try {
                JsonNode root = objectMapper.readTree(entry.getDetail());
                view.setUsername(root.path("username").asText(null));
                view.setUri(root.path("uri").asText(null));
                view.setSuccess(root.path("success").asBoolean(true));
                view.setErrorMessage(root.path("error").asText(null));
            } catch (Exception e) {
                // 明细不是合法 JSON 时不影响列表展示
                log.debug("操作日志明细解析失败: id={}", entry.getId());
            }
        }
        return view;
    }

    private String cut(String value, int maxLength) {
        if (!StringUtils.hasText(value)) {
            return value;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}
