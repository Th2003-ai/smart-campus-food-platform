package com.campus.delivery.modules.task.service;

import com.campus.delivery.common.config.SysConfigService;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.task.support.TaskResult;
import com.campus.delivery.modules.task.support.TaskRunner;
import com.campus.delivery.modules.task.support.TaskWork;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 定时任务注册表：谁在跑、多久跑一次、上次跑得怎么样、现在开没开。
 *
 * <p>为什么需要注册表而不是直接扫 {@code @Scheduled} 注解：
 * 注解只能告诉 Spring「什么时候跑」，给不了「中文名 / 说明 / 开关 / 上次结果」。
 * 由每个任务在启动时显式注册一次（见各 Task 的 {@code @PostConstruct}），
 * 管理端就能拿到一份可读的任务清单，并且能按名字手动触发。
 *
 * <p>开关统一落在 {@code sys_config}：{@code task.<name>.enabled = 1/0}，
 * 没有配置行时默认开启，避免新增任务还要记着建配置。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskRegistry {

    private static final int LAST_RUN_SCAN_LIMIT = 2000;

    private final JdbcTemplate jdbcTemplate;
    private final SysConfigService sysConfigService;
    private final TaskRunner taskRunner;

    private final Map<String, Definition> definitions = new ConcurrentHashMap<>();

    /**
     * 注册一个任务。
     *
     * @param name        任务名（唯一，同时是开关 key 后缀与执行记录里的 task_name）
     * @param title       中文名，管理端展示
     * @param schedule    调度描述（人读的，如「每 30 秒」）
     * @param description 这个任务做什么、为什么需要它
     * @param work        业务逻辑
     */
    public void register(String name, String title, String schedule, String description, TaskWork work) {
        if (definitions.putIfAbsent(name, new Definition(name, title, schedule, description, work)) != null) {
            log.warn("定时任务重复注册（后注册的会被忽略）: {}", name);
            return;
        }
        log.info("定时任务注册: {}（{}，{}）", name, title, schedule);
    }

    /** 管理端清单：任务定义 + 上次执行结果 + 当前开关 */
    public List<Map<String, Object>> list() {
        Map<String, Map<String, Object>> lastRuns = lastRuns();
        List<Definition> sorted = new ArrayList<>(definitions.values());
        sorted.sort(Comparator.comparing(Definition::name));
        List<Map<String, Object>> rows = new ArrayList<>(sorted.size());
        for (Definition def : sorted) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", def.name());
            row.put("title", def.title());
            row.put("schedule", def.schedule());
            row.put("description", def.description());
            row.put("enabled", enabled(def.name()));
            row.put("lastRun", lastRuns.get(def.name()));
            rows.add(row);
        }
        return rows;
    }

    public Collection<Definition> definitions() {
        return definitions.values();
    }

    public Definition get(String name) {
        Definition def = definitions.get(name);
        if (def == null) {
            throw new BusinessException(70030, "定时任务不存在：" + name);
        }
        return def;
    }

    /** 管理端手动触发：忽略开关（我就要它现在跑），但仍受分布式锁保护 */
    public TaskResult trigger(String name) {
        Definition def = get(name);
        log.info("管理端手动触发定时任务: {}", name);
        return def.work().execute(true);
    }

    /** 任务开关是否打开 */
    public boolean enabled(String name) {
        return taskRunner.enabled(name);
    }

    /** 切换任务开关，写 sys_config 并立刻失效本地缓存（最多 30 秒内生效，无需重启） */
    public void setEnabled(String name, boolean enabled) {
        get(name);
        sysConfigService.put("task." + name + ".enabled", enabled ? "1" : "0",
                "定时任务开关：" + enabled);
        log.info("定时任务开关已更新: name={}, enabled={}", name, enabled);
    }

    /** 执行记录（可按任务名过滤） */
    public List<Map<String, Object>> logs(String taskName, int limit) {
        int size = Math.min(Math.max(limit, 1), 200);
        String sql = "SELECT id, task_name AS taskName, task_title AS taskTitle, trigger_type AS triggerType, "
                + "status, scanned, affected, duration_ms AS durationMs, message, error, node, "
                + "create_time AS createTime FROM task_run_log "
                + (taskName == null || taskName.isBlank() ? "" : "WHERE task_name = ? ")
                + "ORDER BY create_time DESC LIMIT ?";
        try {
            if (taskName == null || taskName.isBlank()) {
                return jdbcTemplate.queryForList(sql, size);
            }
            return jdbcTemplate.queryForList(sql, taskName, size);
        } catch (Exception e) {
            // 老库还没执行升级脚本时，任务中心不应该整体 500
            log.warn("查询 task_run_log 失败（请确认已执行升级脚本）: {}", e.getMessage());
            return List.of();
        }
    }

    /** 每个任务的上一次执行结果：一次查询 2000 行，按任务取最新一条 */
    private Map<String, Map<String, Object>> lastRuns() {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT task_name AS taskName, trigger_type AS triggerType, status, scanned, affected, "
                            + "duration_ms AS durationMs, message, error, create_time AS createTime "
                            + "FROM task_run_log ORDER BY create_time DESC LIMIT ?", LAST_RUN_SCAN_LIMIT);
            for (Map<String, Object> row : rows) {
                Object name = row.get("taskName");
                if (name != null) {
                    result.putIfAbsent(String.valueOf(name), row);
                }
            }
        } catch (Exception e) {
            log.warn("查询任务最近执行记录失败（请确认已执行升级脚本）: {}", e.getMessage());
        }
        return result;
    }

    /** 任务定义（不可变） */
    public record Definition(String name, String title, String schedule, String description, TaskWork work) {
    }
}