package com.campus.delivery.modules.ai.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 大模型调用的轻量熔断器（不引入 resilience4j，避免新增依赖）。
 *
 * <p>为什么必须有：当 API Key 欠费、模型下线、上游大范围 5xx 时，如果每个请求
 * 都老老实实等满超时（45 秒）再降级，Tomcat 线程会被迅速占满，
 * 一个上游故障会演变成整个站点不可用。熔断器的作用是「连续失败 N 次后直接快速失败」，
 * 等冷却期结束再放少量请求试探。
 *
 * <p>实现刻意保持极简：半开状态不做「只放一个请求」的精细控制，
 * 冷却期结束后直接全部放行——AI 调用都有降级路径，多试几次的成本可控。
 */
@Slf4j
@Component
public class LlmCircuitBreaker {

    @Value("${campus.ai.circuit-failure-threshold:5}")
    private int failureThreshold;

    @Value("${campus.ai.circuit-open-seconds:30}")
    private long openSeconds;

    /** 连续失败次数（成功一次即清零） */
    private int consecutiveFailures;

    /** 熔断截止时间戳（毫秒），0 表示未熔断 */
    private volatile long openUntil;

    /** 是否允许放行本次调用 */
    public synchronized boolean allow() {
        long now = System.currentTimeMillis();
        if (openUntil == 0L) {
            return true;
        }
        if (now >= openUntil) {
            // 冷却结束：进入半开（这里简化为直接放行），并清掉失败计数重新观察
            openUntil = 0L;
            consecutiveFailures = 0;
            log.info("AI 熔断冷却结束，恢复放行请求");
            return true;
        }
        return false;
    }

    /** 调用成功：失败计数清零，若处于熔断则立即恢复 */
    public synchronized void onSuccess() {
        consecutiveFailures = 0;
        if (openUntil != 0L) {
            openUntil = 0L;
            log.info("AI 调用恢复正常，熔断解除");
        }
    }

    /** 调用失败：累计连续失败次数，达到阈值后打开熔断 */
    public synchronized void onFailure() {
        consecutiveFailures++;
        if (consecutiveFailures >= Math.max(failureThreshold, 1) && openUntil == 0L) {
            openUntil = System.currentTimeMillis() + Math.max(openSeconds, 1) * 1000L;
            log.error("AI 连续失败 {} 次，熔断 {} 秒（期间请求直接走降级）",
                    consecutiveFailures, openSeconds);
        }
    }

    /** 运维视图：当前是否熔断、失败次数、还剩多久恢复 */
    public Map<String, Object> snapshot() {
        long now = System.currentTimeMillis();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("open", openUntil > now);
        map.put("consecutiveFailures", consecutiveFailures);
        map.put("openUntil", openUntil == 0L ? null : openUntil);
        map.put("remainingMs", openUntil > now ? openUntil - now : 0L);
        map.put("failureThreshold", failureThreshold);
        map.put("openSeconds", openSeconds);
        return map;
    }
}