package com.campus.delivery.modules.task.support;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 定时任务的分布式锁（Redis SET NX PX + Lua 安全释放）。
 *
 * <p>为什么需要它：多实例部署时，每个实例都会各自触发 {@code @Scheduled}。
 * 订单超时任务靠 {@code ZREM} 的返回值天然抢占，所以以前不需要锁；
 * 但「对账、清理、回写」这类任务重复执行没有意义，甚至可能重复计数。
 *
 * <p>为什么用 Lua 释放：先 GET 比对 token 再 DEL，避免「任务执行超过 TTL，
 * 锁已过期被别的实例拿走，自己再 DEL 把别人的锁删掉」。
 *
 * <p>Redis 不可用时的策略：**降级为无锁执行**并打 WARN。
 * 宁可多跑一次（任务都写成幂等），也不要因为缓存故障让订单永远不被取消。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskLock {

    private static final String KEY_PREFIX = "lock:task:";

    /** token 相同才删除，保证「谁加的锁谁释放」 */
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    /**
     * 尝试加锁。
     *
     * @param taskName 任务名（拼进 key，避免不同任务互斥）
     * @param ttl      锁有效期；必须大于任务最长执行时间，防止死锁
     * @return 抢到返回 token（释放时校验）；没抢到返回 {@code null}；
     *         Redis 故障返回 {@value #DEGRADED}（调用方照常执行，不做互斥）
     */
    public String tryLock(String taskName, Duration ttl) {
        String key = KEY_PREFIX + taskName;
        String token = UUID.randomUUID().toString().replace("-", "");
        try {
            Boolean ok = redisTemplate.opsForValue().setIfAbsent(key, token, ttl);
            return Boolean.TRUE.equals(ok) ? token : null;
        } catch (Exception e) {
            log.warn("任务锁不可用，本次降级为无锁执行: task={}, err={}", taskName, e.getMessage());
            return DEGRADED;
        }
    }

    /** 释放锁；token 不匹配或 Redis 异常都只记日志 */
    public void unlock(String taskName, String token) {
        if (token == null || DEGRADED.equals(token)) {
            return;
        }
        try {
            redisTemplate.execute(UNLOCK_SCRIPT, List.of(KEY_PREFIX + taskName), token);
        } catch (Exception e) {
            log.warn("释放任务锁失败（将等待 TTL 自动过期）: task={}, err={}", taskName, e.getMessage());
        }
    }

    /** 表示「Redis 不可用，已降级为无锁」的哨兵值 */
    public static final String DEGRADED = "__no_redis__";
}