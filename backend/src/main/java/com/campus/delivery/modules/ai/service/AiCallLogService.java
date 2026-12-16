package com.campus.delivery.modules.ai.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 调用观测：把每次调用的耗时、Token、成功失败落库并做内存统计。
 *
 * <p>补的缺口：之前 {@code LlmClient} 只取 {@code message.content}，
 * 把上游返回的 {@code usage} 整个丢掉，因此「一次 AI 点餐花多少 Token」
 * 「哪个能力最贵」「平均延迟多少」「最近一次失败为什么」全都答不上来。
 *
 * <p>设计取舍：
 * <ul>
 *   <li>写库用 {@code @Async} + try/catch：观测数据丢了可以接受，绝不能因为写日志失败影响业务；</li>
 *   <li>同时维护一份内存统计，供健康检查接口秒级返回（不查库）；</li>
 *   <li>上游没有返回 usage（流式常见）时 Token 记为 null，不估算、不编造。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiCallLogService {

    private static final String INSERT_SQL = "INSERT INTO ai_call_log "
            + "(id, capability, provider, model, prompt_tokens, completion_tokens, total_tokens, "
            + "latency_ms, success, error_code, error_msg, create_time) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    @Value("${campus.ai.call-log-enabled:true}")
    private boolean callLogEnabled;

    private final Map<String, Stat> stats = new ConcurrentHashMap<>();
    private long totalCalls;
    private long totalFailures;

    /**
     * 一次调用的记录。
     *
     * @param capability       能力标识：nl-order / semantic-search / chatbot / review-analysis ...
     * @param promptTokens     输入 Token（上游未返回时为 null）
     * @param completionTokens 输出 Token（上游未返回时为 null）
     */
    public record Call(String capability, String provider, String model,
                       Integer promptTokens, Integer completionTokens,
                       long latencyMs, boolean success, Integer errorCode, String errorMsg) {
    }

    /** 记录一次调用：先更新内存统计，再异步落库 */
    @Async
    public void record(Call call) {
        if (call == null) {
            return;
        }
        try {
            updateStats(call);
            if (callLogEnabled) {
                insert(call);
            }
        } catch (Exception e) {
            log.debug("记录 AI 调用日志失败（忽略）: {}", e.getMessage());
        }
    }

    /** 运维视图：总量、失败率、按能力的平均耗时与 Token */
    public Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        long calls = totalCalls;
        long failures = totalFailures;
        result.put("totalCalls", calls);
        result.put("failures", failures);
        result.put("failureRate", calls == 0 ? 0.0 : Math.round(failures * 1000.0 / calls) / 10.0);
        List<Map<String, Object>> byCapability = new ArrayList<>();
        stats.forEach((capability, stat) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("capability", capability);
            row.put("calls", stat.calls);
            row.put("failures", stat.failures);
            row.put("avgLatencyMs", stat.calls == 0 ? 0 : stat.latencySum / stat.calls);
            row.put("promptTokens", stat.promptTokens);
            row.put("completionTokens", stat.completionTokens);
            row.put("lastError", stat.lastError);
            row.put("lastAt", stat.lastAt);
            byCapability.add(row);
        });
        byCapability.sort((a, b) -> Long.compare((long) b.get("calls"), (long) a.get("calls")));
        result.put("capabilities", byCapability);
        return result;
    }

    /** 最近的调用记录（管理端排查用） */
    public List<Map<String, Object>> recent(int limit) {
        int size = Math.min(Math.max(limit, 1), 200);
        try {
            return jdbcTemplate.queryForList(
                    "SELECT capability, provider, model, prompt_tokens AS promptTokens, "
                            + "completion_tokens AS completionTokens, total_tokens AS totalTokens, "
                            + "latency_ms AS latencyMs, success, error_code AS errorCode, "
                            + "error_msg AS errorMsg, create_time AS createTime "
                            + "FROM ai_call_log ORDER BY create_time DESC LIMIT ?", size);
        } catch (Exception e) {
            log.warn("查询 ai_call_log 失败（请确认已执行升级脚本）: {}", e.getMessage());
            return List.of();
        }
    }

    // ------------------------------------------------------------------

    private void updateStats(Call call) {
        String capability = call.capability() == null ? "unknown" : call.capability();
        Stat stat = stats.computeIfAbsent(capability, key -> new Stat());
        synchronized (stat) {
            stat.calls++;
            stat.latencySum += Math.max(call.latencyMs(), 0);
            if (call.promptTokens() != null) {
                stat.promptTokens += call.promptTokens();
            }
            if (call.completionTokens() != null) {
                stat.completionTokens += call.completionTokens();
            }
            if (!call.success()) {
                stat.failures++;
                stat.lastError = call.errorCode() == null
                        ? call.errorMsg()
                        : call.errorCode() + " " + (call.errorMsg() == null ? "" : call.errorMsg());
            }
            stat.lastAt = LocalDateTime.now();
        }
        synchronized (this) {
            totalCalls++;
            if (!call.success()) {
                totalFailures++;
            }
        }
    }

    private void insert(Call call) {
        Integer prompt = call.promptTokens();
        Integer completion = call.completionTokens();
        Integer total = (prompt == null && completion == null) ? null
                : (prompt == null ? 0 : prompt) + (completion == null ? 0 : completion);
        jdbcTemplate.update(INSERT_SQL,
                UUID.randomUUID().toString().replace("-", ""),
                call.capability(),
                call.provider(),
                call.model(),
                prompt,
                completion,
                total,
                call.latencyMs(),
                call.success() ? 1 : 0,
                call.errorCode(),
                abbreviate(call.errorMsg(), 480),
                LocalDateTime.now());
    }

    private String abbreviate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "...";
    }

    /** 单能力累计统计（synchronized 保护，调用频率不高，锁竞争可忽略） */
    private static final class Stat {
        private long calls;
        private long failures;
        private long latencySum;
        private long promptTokens;
        private long completionTokens;
        private String lastError;
        private LocalDateTime lastAt;
    }
}