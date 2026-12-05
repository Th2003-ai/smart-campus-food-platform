package com.campus.delivery.modules.ai.task;

import com.campus.delivery.common.config.SysConfigService;
import com.campus.delivery.modules.ai.client.LlmClient;
import com.campus.delivery.modules.ai.service.ReviewAnalysisService;
import com.campus.delivery.modules.task.service.TaskRegistry;
import com.campus.delivery.modules.task.support.TaskResult;
import com.campus.delivery.modules.task.support.TaskRunner;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 评价 AI 分析失败重试。
 *
 * <p>补的漏洞：{@code ReviewAnalysisService} 在解析失败时提示「等待重试」，
 * 但**根本没有任何重试机制** —— 分析失败的评价永远不会再被分析，
 * 商户端标签云就少一部分数据，而且没人知道少了多少。
 *
 * <p>两条捞取口径：
 * <ol>
 *   <li>{@code ai_status = 2}（失败）且 {@code ai_retry_count < 3}；</li>
 *   <li>{@code ai_status = 0}（待分析）且创建超过 5 分钟 —— 兜住「异步任务丢失 / 应用重启」。</li>
 * </ol>
 *
 * <p>每轮最多 20 条，避免一次重试把 AI 并发额度打满、影响学生端正常使用。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewAiRetryTask {

    public static final String TASK_NAME = "review-ai-retry";
    private static final String TASK_TITLE = "评价 AI 分析补偿重试";
    private static final String TASK_SCHEDULE = "每 5 分钟";
    private static final String TASK_DESC = "重试分析失败或未完成的评价（最多 3 次），"
            + "兜住模型抖动、异步任务丢失、应用重启导致的标签缺失。";

    /** 每轮最多处理条数 */
    private static final int LIMIT = 20;
    /** 最多自动重试次数 */
    private static final int MAX_RETRY = 3;
    /** 「待分析」超过多少分钟仍未完成才由本任务接手 */
    private static final int PENDING_TIMEOUT_MINUTES = 5;

    private final JdbcTemplate jdbcTemplate;
    private final ReviewAnalysisService reviewAnalysisService;
    private final SysConfigService sysConfigService;
    private final LlmClient llmClient;
    private final TaskRunner taskRunner;
    private final TaskRegistry taskRegistry;

    @PostConstruct
    public void register() {
        taskRegistry.register(TASK_NAME, TASK_TITLE, TASK_SCHEDULE, TASK_DESC, this::execute);
    }

    @Scheduled(fixedDelayString = "${campus.ai.review-retry-ms:300000}",
            initialDelayString = "${campus.ai.review-retry-initial-delay-ms:120000}")
    public void scheduledRun() {
        execute(false);
    }

    private TaskResult execute(boolean force) {
        return taskRunner.run(TASK_NAME, TASK_TITLE, force ? "MANUAL" : "CRON", force, this::retry);
    }

    private TaskResult retry() {
        if (!sysConfigService.getBoolean("ai.review.auto-analyze", true)) {
            return TaskResult.empty("评价自动分析已关闭（ai.review.auto-analyze）");
        }
        if (!llmClient.available()) {
            return TaskResult.empty("大模型能力未启用，跳过重试");
        }

        List<String> reviewIds;
        try {
            reviewIds = jdbcTemplate.queryForList(
                    "SELECT id FROM review WHERE content IS NOT NULL AND content <> '' AND ("
                            + "(ai_status = 2 AND IFNULL(ai_retry_count, 0) < ?) "
                            + "OR (ai_status = 0 AND create_time < DATE_SUB(NOW(), INTERVAL ? MINUTE))"
                            + ") ORDER BY create_time ASC LIMIT ?",
                    String.class, MAX_RETRY, PENDING_TIMEOUT_MINUTES, LIMIT);
        } catch (Exception e) {
            log.error("查询待重试评价失败: {}", e.getMessage());
            return TaskResult.empty("查询失败：" + e.getMessage());
        }
        if (reviewIds.isEmpty()) {
            return TaskResult.of(0, 0, "没有需要重试的评价");
        }

        int success = 0;
        int failed = 0;
        for (String reviewId : reviewIds) {
            try {
                Object result = reviewAnalysisService.analyze(reviewId).get("success");
                if (Boolean.TRUE.equals(result)) {
                    success++;
                } else {
                    failed++;
                }
            } catch (Exception e) {
                failed++;
                log.warn("重试评价分析失败: reviewId={}, err={}", reviewId, e.getMessage());
            }
        }
        String message = "重试 " + reviewIds.size() + " 条评价，成功 " + success + " 条，失败 " + failed + " 条";
        return TaskResult.of(reviewIds.size(), success, message);
    }
}