package com.campus.delivery.modules.admin.task;

import com.campus.delivery.modules.admin.service.DashboardService;
import com.campus.delivery.modules.task.service.TaskRegistry;
import com.campus.delivery.modules.task.support.TaskResult;
import com.campus.delivery.modules.task.support.TaskRunner;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 管理端看板缓存预热。
 *
 * <p>解决的问题：{@code DashboardService.overview()} 里有 8 个 {@code COUNT(*)}
 * 和一个全表 {@code SUM}，以前每次打开管理端首页都实时跑一遍。
 * 现在看板走 60 秒缓存，本任务每 5 分钟主动重算一次，让缓存保持热数据，
 * 打开页面基本不再触发全表聚合。
 *
 * <p>为什么放在定时任务里而不是「第一次请求时预热」：
 * 冷启动后的第一个管理员仍然要等一次慢查询；定时预热把这份等待挪到后台。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DashboardWarmupTask {

    public static final String TASK_NAME = "dashboard-cache-warmup";
    private static final String TASK_TITLE = "管理端看板缓存预热";
    private static final String TASK_SCHEDULE = "每 5 分钟";
    private static final String TASK_DESC = "重算管理端看板核心指标并回填缓存，避免每次打开看板都跑全表聚合查询。";

    private final DashboardService dashboardService;
    private final TaskRunner taskRunner;
    private final TaskRegistry taskRegistry;

    /** 预热间隔；关闭缓存时可关掉本任务 */
    @Value("${campus.dashboard.warmup-enabled:true}")
    private boolean warmupEnabled;

    @PostConstruct
    public void register() {
        taskRegistry.register(TASK_NAME, TASK_TITLE, TASK_SCHEDULE, TASK_DESC, this::execute);
    }

    @Scheduled(fixedDelayString = "${campus.dashboard.warmup-ms:300000}",
            initialDelayString = "${campus.dashboard.warmup-initial-delay-ms:60000}")
    public void scheduledRun() {
        execute(false);
    }

    private TaskResult execute(boolean force) {
        return taskRunner.run(TASK_NAME, TASK_TITLE, force ? "MANUAL" : "CRON", force, this::warmup);
    }

    private TaskResult warmup() {
        if (!warmupEnabled) {
            return TaskResult.empty("看板预热已关闭（campus.dashboard.warmup-enabled=false）");
        }
        dashboardService.refreshOverview();
        return TaskResult.of(1, 1, "看板核心指标已重算并写入缓存");
    }
}