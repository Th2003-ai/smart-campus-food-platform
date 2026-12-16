package com.campus.delivery.modules.task.support;

import com.campus.delivery.common.config.SysConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 定时任务统一执行器：开关 → 分布式锁 → 执行 → 落执行记录。
 *
 * <p>把这段「仪式性代码」收敛到一处之后，每个业务任务只需要提供
 * 「扫什么、改什么、返回 {@link TaskResult}」，不再各自重复 try/catch、不再只写一行日志。
 *
 * <p>几个关键约定：
 * <ul>
 *   <li><b>异常不抛出</b>：定时任务抛异常只会进日志，没人看见。这里统一捕获，
 *       把失败原因写进 {@code task_run_log}，管理端任务中心直接可见；</li>
 *   <li><b>执行记录只在真正执行时写</b>：功能关闭、抢锁失败不落表，否则 30 秒一次会把日志表刷爆；</li>
 *   <li><b>记录失败不影响任务</b>：写日志本身出错只打 WARN。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskRunner {

    /** 锁 TTL：比任何任务的预期耗时都长，防止任务执行中锁被抢 */
    private static final Duration LOCK_TTL = Duration.ofMinutes(5);

    private static final String INSERT_LOG = "INSERT INTO task_run_log "
            + "(id, task_name, task_title, trigger_type, status, scanned, affected, duration_ms, message, error, node, create_time) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final TaskLock taskLock;
    private final SysConfigService sysConfigService;
    private final JdbcTemplate jdbcTemplate;

    /** 全局总闸：fault 时可在配置中心一键停掉所有定时任务 */
    @Value("${campus.task.enabled:true}")
    private boolean globalEnabled;

    /** 集群节点标识，写进执行记录，便于排查「哪个实例跑的」 */
    private String nodeName;

    /**
     * 执行一次任务。
     *
     * @param name    任务名（同时是开关 key 的后缀）
     * @param title   任务中文名（落库便于人看）
     * @param trigger CRON 自动触发 / MANUAL 管理端手动
     * @param force   true 时忽略开关（手动触发语义：我就要它现在跑）
     * @param action  真正的业务逻辑
     */
    public TaskResult run(String name, String title, String trigger, boolean force, Supplier<TaskResult> action) {
        if (!force && !enabled(name)) {
            log.debug("定时任务已关闭，跳过: {}", name);
            return TaskResult.empty("任务已关闭");
        }

        String token = taskLock.tryLock(name, LOCK_TTL);
        if (token == null) {
            // 另一个实例正在跑：正常现象，不落库、不打 WARN
            log.debug("任务正在其他实例执行，本次跳过: {}", name);
            return TaskResult.empty("其他实例正在执行");
        }

        long start = System.currentTimeMillis();
        String error = null;
        TaskResult result = null;
        String status = "SUCCESS";
        try {
            result = action.get();
            if (result == null) {
                result = TaskResult.empty(null);
            }
        } catch (Throwable e) {
            status = "FAILED";
            error = abbreviate(e.toString() + (e.getMessage() == null ? "" : "：" + e.getMessage()), 900);
            log.error("定时任务执行失败: {}", name, e);
        } finally {
            taskLock.unlock(name, token);
        }

        long duration = System.currentTimeMillis() - start;
        TaskResult finalResult = result == null ? TaskResult.empty(null) : result;
        writeLog(name, title, trigger, status, finalResult, duration, error);

        if ("FAILED".equals(status)) {
            log.warn("定时任务结束（失败）: name={}, 耗时={}ms, err={}", name, duration, error);
        } else {
            log.info("定时任务结束: name={}, 扫描={}, 处理={}, 耗时={}ms, {}",
                    name, finalResult.getScanned(), finalResult.getAffected(), duration,
                    finalResult.getMessage() == null ? "" : finalResult.getMessage());
        }
        return finalResult;
    }

    /** 任务是否启用：全局总闸 AND 单项开关（默认 true，不需要给每个任务都建配置行） */
    public boolean enabled(String name) {
        if (!globalEnabled) {
            return false;
        }
        return sysConfigService.getBoolean("task." + name + ".enabled", true);
    }

    /** 节点名：取主机名，取不到就用 unknown */
    public String node() {
        if (nodeName == null) {
            try {
                nodeName = InetAddress.getLocalHost().getHostName();
            } catch (Exception e) {
                nodeName = "unknown";
            }
        }
        return nodeName;
    }

    private void writeLog(String name, String title, String trigger, String status,
                          TaskResult result, long durationMs, String error) {
        try {
            jdbcTemplate.update(INSERT_LOG,
                    UUID.randomUUID().toString().replace("-", ""),
                    name,
                    title,
                    trigger,
                    status,
                    result.getScanned(),
                    result.getAffected(),
                    durationMs,
                    abbreviate(result.getMessage(), 480),
                    error,
                    node(),
                    LocalDateTime.now());
        } catch (Exception e) {
            // 记录失败不能影响任务本身（例如老库还没执行升级脚本）
            log.warn("写任务执行记录失败（请确认已执行 task_run_log 升级脚本）: task={}, err={}", name, e.getMessage());
        }
    }

    private String abbreviate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "...";
    }
}