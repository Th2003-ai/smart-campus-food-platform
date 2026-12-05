package com.campus.delivery.modules.task.task;

import com.campus.delivery.modules.task.service.TaskRegistry;
import com.campus.delivery.modules.task.support.TaskResult;
import com.campus.delivery.modules.task.support.TaskRunner;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 观测数据保留策略。
 *
 * <p>新增的 {@code task_run_log} 与 {@code ai_call_log} 都是「写多读少」的观测表：
 * 10 个任务、每 30 秒一次，一天就是近 3 万行；AI 调用日志同理。
 * 不清理的话，几个月后查询任务中心会明显变慢，也会掩盖真正需要关注的数据。
 *
 * <p>保留期：任务执行记录 7 天、AI 调用记录 30 天（可配置）。
 * 注意这里**不动** {@code operation_log} 等审计数据——审计保留周期属于合规问题，应由专人决定。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataRetentionTask {

    public static final String TASK_NAME = "observability-data-retention";
    private static final String TASK_TITLE = "观测数据保留清理";
    private static final String TASK_SCHEDULE = "每天 03:30";
    private static final String TASK_DESC = "清理过期的 task_run_log 与 ai_call_log，"
            + "避免观测表无限增长拖慢任务中心与 AI 调用查询；不动审计日志。";

    private final JdbcTemplate jdbcTemplate;
    private final TaskRunner taskRunner;
    private final TaskRegistry taskRegistry;

    @Value("${campus.task.log-retain-days:7}")
    private int taskLogRetainDays;

    @Value("${campus.ai.call-log-retain-days:30}")
    private int aiCallLogRetainDays;

    @PostConstruct
    public void register() {
        taskRegistry.register(TASK_NAME, TASK_TITLE, TASK_SCHEDULE, TASK_DESC, this::execute);
    }

    @Scheduled(cron = "${campus.task.retention-cron:0 30 3 * * ?}")
    public void scheduledRun() {
        execute(false);
    }

    private TaskResult execute(boolean force) {
        return taskRunner.run(TASK_NAME, TASK_TITLE, force ? "MANUAL" : "CRON", force, this::cleanup);
    }

    private TaskResult cleanup() {
        int taskDeleted = deleteOld("task_run_log", taskLogRetainDays);
        int aiDeleted = deleteOld("ai_call_log", aiCallLogRetainDays);
        String message = "清理 task_run_log " + taskDeleted + " 行（保留 " + taskLogRetainDays + " 天）、"
                + "ai_call_log " + aiDeleted + " 行（保留 " + aiCallLogRetainDays + " 天）";
        return TaskResult.of(taskDeleted + aiDeleted, taskDeleted + aiDeleted, message);
    }

    /** 表名来自常量白名单，不存在注入风险；表不存在时按 0 处理 */
    private int deleteOld(String table, int retainDays) {
        if (retainDays <= 0) {
            return 0;
        }
        try {
            return jdbcTemplate.update(
                    "DELETE FROM " + table + " WHERE create_time < DATE_SUB(NOW(), INTERVAL ? DAY)", retainDays);
        } catch (Exception e) {
            log.warn("清理 {} 失败: {}", table, e.getMessage());
            return 0;
        }
    }
}