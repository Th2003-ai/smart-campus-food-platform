package com.campus.delivery.modules.ai.task;

import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.modules.task.service.TaskRegistry;
import com.campus.delivery.modules.task.support.TaskResult;
import com.campus.delivery.modules.task.support.TaskRunner;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 知识库命中次数回写。
 *
 * <p>补的漏洞：{@code knowledge_base.hit_count} 字段一直存在、排序也用了它，
 * 但**全项目没有任何地方给它 +1**，所以「按命中次数排序」永远是 0，
 * 热门问答推荐形同虚设。
 *
 * <p>为什么先写 Redis Hash 再批量回写：客服问答是读路径，若每次命中都
 * {@code UPDATE knowledge_base SET hit_count = hit_count + 1}，热门问答行会被反复加锁，
 * 成为写热点。这里每次命中只做一次 {@code HINCRBY}（内存操作），
 * 由本任务每 5 分钟批量落库一次。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeHitFlushTask {

    public static final String TASK_NAME = "knowledge-hit-flush";
    private static final String TASK_TITLE = "知识库命中次数回写";
    private static final String TASK_SCHEDULE = "每 5 分钟";
    private static final String TASK_DESC = "把 Redis 中累计的知识库命中次数批量回写到 knowledge_base.hit_count，"
            + "让「按热度排序」真正生效，同时避免读路径的写热点。";

    /** 单次最多回写多少条，避免 hash 很大时长时间占锁 */
    private static final int LIMIT = 500;

    private final StringRedisTemplate redisTemplate;
    private final JdbcTemplate jdbcTemplate;
    private final TaskRunner taskRunner;
    private final TaskRegistry taskRegistry;

    @PostConstruct
    public void register() {
        taskRegistry.register(TASK_NAME, TASK_TITLE, TASK_SCHEDULE, TASK_DESC, this::execute);
    }

    @Scheduled(fixedDelayString = "${campus.ai.kb-hit-flush-ms:300000}",
            initialDelayString = "${campus.ai.kb-hit-flush-initial-delay-ms:60000}")
    public void scheduledRun() {
        execute(false);
    }

    private TaskResult execute(boolean force) {
        return taskRunner.run(TASK_NAME, TASK_TITLE, force ? "MANUAL" : "CRON", force, this::flush);
    }

    private TaskResult flush() {
        HashOperations<String, String, String> hash = redisTemplate.<String, String>opsForHash();
        Map<String, String> pending;
        try {
            pending = hash.entries(RedisKeys.AI_KB_HIT);
        } catch (Exception e) {
            // Redis 不可用：计数还在内存里等着，下次再回写
            log.warn("读取知识库命中计数失败: {}", e.getMessage());
            return TaskResult.empty("Redis 不可用，跳过本轮");
        }
        if (pending.isEmpty()) {
            return TaskResult.of(0, 0, "没有待回写的命中次数");
        }

        List<String> flushed = new ArrayList<>();
        int affected = 0;
        int failed = 0;
        int handled = 0;
        for (Map.Entry<String, String> entry : pending.entrySet()) {
            if (handled++ >= LIMIT) {
                break;
            }
            String kbId = entry.getKey();
            long delta;
            try {
                delta = Long.parseLong(entry.getValue());
            } catch (NumberFormatException e) {
                // 脏数据：直接清掉，避免每条都失败
                flushed.add(kbId);
                continue;
            }
            if (delta <= 0) {
                flushed.add(kbId);
                continue;
            }
            try {
                affected += jdbcTemplate.update(
                        "UPDATE knowledge_base SET hit_count = hit_count + ? WHERE id = ?", delta, kbId);
                flushed.add(kbId);
            } catch (Exception e) {
                failed++;
                log.warn("回写知识库命中次数失败: kbId={}, delta={}, err={}", kbId, delta, e.getMessage());
            }
        }

        if (!flushed.isEmpty()) {
            try {
                hash.delete(RedisKeys.AI_KB_HIT, flushed.toArray());
            } catch (Exception e) {
                // 删除失败最多导致重复累加一次；计数类指标可以接受
                log.warn("清理已回写的命中计数失败: {}", e.getMessage());
            }
        }
        String message = "回写 " + affected + " 条知识库命中次数"
                + (failed > 0 ? "，失败 " + failed + " 条（保留待下轮）" : "")
                + "，剩余 " + Math.max(0, pending.size() - flushed.size()) + " 条";
        return TaskResult.of(pending.size(), affected, message);
    }
}