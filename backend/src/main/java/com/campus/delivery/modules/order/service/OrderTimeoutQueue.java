package com.campus.delivery.modules.order.service;

import com.campus.delivery.common.config.SysConfigService;
import com.campus.delivery.common.constant.RedisKeys;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 订单超时未接单延时队列（Redis ZSet）。
 *
 * <p>为什么用 Redis 而不是数据库轮询全表：
 * <ul>
 *   <li>ZSet 的 score 自带排序，{@code ZRANGEBYSCORE 0 now} 直接取出到期订单，O(log N)；</li>
 *   <li>数据库按 create_time 扫「待接单」订单，随着历史订单增长会越来越慢；</li>
 *   <li>多实例部署时，{@code ZREM} 的返回值天然实现了「谁删到谁处理」的抢占语义，
 *       不需要额外的分布式锁。</li>
 * </ul>
 *
 * <p>成员设计：member = orderId，score = 到期时间（epoch 毫秒）。
 * 下单入队、接单/拒单/取消出队。
 *
 * <p>超时分钟数来自 {@code sys_config.order.auto.cancel.minutes}（{@link SysConfigService}
 * 自带 30 秒本地缓存）；配成 0 或负数表示关闭该功能。
 *
 * <p><b>失败重试（2026-12 补充）</b>：取消订单失败时用 {@link #requeue(String)} 把订单
 * 放回队列（30 秒后重试），并用 {@code order:timeout:try:{orderId}} 计数；
 * 超过 {@value #MAX_REQUEUE} 次进死信 {@code order:timeout:dead}，
 * 由数据库对账任务兜底 —— 之前这里没有任何补偿，一次异常就会让订单永久卡在「待接单」。
 *
 * <p>这里刻意用 {@link StringRedisTemplate} 而不是全局的 {@code RedisTemplate<String,Object>}：
 * 后者的 value 序列化器是 {@code GenericJackson2JsonRedisSerializer}，
 * 会把 member 写成 {@code "orderId"}（带引号），在 redis-cli 里既难读，
 * 也没法直接用原始 ID 做 ZREM。ZSet 的 member 是业务主键，用纯字符串最直观。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderTimeoutQueue {

    /** 默认 15 分钟未接单自动取消 */
    private static final int DEFAULT_MINUTES = 15;

    /** 单次最多取多少条到期订单 */
    public static final int CLAIM_BATCH = 50;

    /** 取消失败后最多回队重试几次，超过进死信 */
    private static final int MAX_REQUEUE = 5;

    /** 重试间隔：30 秒后再试一次，给数据库/事务一点恢复时间 */
    private static final long RETRY_DELAY_MS = 30_000L;

    /** 重试计数保留 1 小时，足够覆盖所有重试轮次，也不会在 Redis 里永久堆积 */
    private static final long ATTEMPT_TTL_HOURS = 1L;

    private final StringRedisTemplate redisTemplate;
    private final SysConfigService sysConfigService;

    /** 读取「超时未接单自动取消」的分钟数；0 或负数表示功能关闭 */
    public int autoCancelMinutes() {
        return sysConfigService.getInt("order.auto.cancel.minutes", DEFAULT_MINUTES);
    }

    /**
     * 下单后把订单放入延时队列。
     *
     * <p>Redis 异常只记日志不抛错：下单是主流程，不能因为队列不可用而失败；
     * 最坏情况是这一单不会被自动取消，但「兜底对账」任务会按数据库状态补上。
     */
    public void enqueue(String orderId) {
        int minutes = autoCancelMinutes();
        if (minutes <= 0) {
            return;
        }
        try {
            long deadline = System.currentTimeMillis() + minutes * 60_000L;
            redisTemplate.opsForZSet().add(RedisKeys.ORDER_TIMEOUT_QUEUE, orderId, deadline);
            log.debug("订单进入超时队列: orderId={}, 截止={}ms", orderId, deadline);
        } catch (Exception e) {
            log.warn("订单入超时队列失败（不影响下单）: orderId={}, err={}", orderId, e.getMessage());
        }
    }

    /** 商户接单 / 拒单 / 学生取消 / 自动取消成功后出队，并清掉重试计数 */
    public void remove(String orderId) {
        try {
            redisTemplate.opsForZSet().remove(RedisKeys.ORDER_TIMEOUT_QUEUE, orderId);
        } catch (Exception e) {
            log.warn("订单出超时队列失败: orderId={}, err={}", orderId, e.getMessage());
        }
        clearAttempt(orderId);
    }

    /** 处理完成（无论是否真的取消），清掉重试计数，避免影响同一订单未来的重试判断 */
    public void markProcessed(String orderId) {
        clearAttempt(orderId);
    }

    /**
     * 取消失败后回队重试。
     *
     * @return true 已回队；false 已超过重试上限，转入死信（交给对账任务兜底）
     */
    public boolean requeue(String orderId) {
        long attempts = incrementAttempt(orderId);
        if (attempts > MAX_REQUEUE) {
            try {
                redisTemplate.opsForZSet().add(RedisKeys.ORDER_TIMEOUT_DEAD, orderId, System.currentTimeMillis());
            } catch (Exception e) {
                log.warn("写入超时死信失败: orderId={}, err={}", orderId, e.getMessage());
            }
            log.error("订单超时取消失败已超过 {} 次，转入死信等待对账兜底: orderId={}", MAX_REQUEUE, orderId);
            return false;
        }
        try {
            redisTemplate.opsForZSet().add(RedisKeys.ORDER_TIMEOUT_QUEUE, orderId,
                    System.currentTimeMillis() + RETRY_DELAY_MS);
            log.warn("订单重新入超时队列（第 {} 次重试）: orderId={}", attempts, orderId);
            return true;
        } catch (Exception e) {
            log.error("订单回队失败: orderId={}, err={}", orderId, e.getMessage());
            return false;
        }
    }

    /**
     * 取出并「占用」已到期订单。
     *
     * <p>先查出到期成员，再逐个 {@code ZREM}：只有删除成功（返回 1）的实例才处理，
     * 避免多实例重复取消同一单。
     */
    public List<String> claimDue() {
        return claimDue(CLAIM_BATCH);
    }

    /**
     * 按指定批量取出到期订单。
     *
     * <p>扫描任务会循环调用本方法，直到取不满一批为止 —— 单批 50 条 + 每分钟一轮的旧逻辑，
     * 在积压 300 单时要 6 分钟才能清完，最后一批的实际取消时间会被放大约 6 倍。
     */
    public List<String> claimDue(int limit) {
        List<String> claimed = new ArrayList<>();
        try {
            long now = System.currentTimeMillis();
            Set<String> due = redisTemplate.opsForZSet()
                    .rangeByScore(RedisKeys.ORDER_TIMEOUT_QUEUE, 0, now, 0, limit);
            if (due == null || due.isEmpty()) {
                return claimed;
            }
            for (String orderId : due) {
                Long removed = redisTemplate.opsForZSet().remove(RedisKeys.ORDER_TIMEOUT_QUEUE, orderId);
                if (removed != null && removed > 0) {
                    claimed.add(orderId);
                }
            }
        } catch (Exception e) {
            log.warn("扫描超时队列失败: {}", e.getMessage());
        }
        return claimed;
    }

    /** 队列积压量（运维观察用）；Redis 不可用时返回 -1 */
    public long size() {
        try {
            Long size = redisTemplate.opsForZSet().zCard(RedisKeys.ORDER_TIMEOUT_QUEUE);
            return size == null ? 0 : size;
        } catch (Exception e) {
            return -1;
        }
    }

    /** 死信积压量（连续失败、等待对账的订单数） */
    public long deadSize() {
        try {
            Long size = redisTemplate.opsForZSet().zCard(RedisKeys.ORDER_TIMEOUT_DEAD);
            return size == null ? 0 : size;
        } catch (Exception e) {
            return -1;
        }
    }

    // ------------------------------------------------------------------

    private long incrementAttempt(String orderId) {
        String key = RedisKeys.ORDER_TIMEOUT_ATTEMPT + orderId;
        try {
            Long count = redisTemplate.opsForValue().increment(key);
            redisTemplate.expire(key, ATTEMPT_TTL_HOURS, TimeUnit.HOURS);
            return count == null ? 1L : count;
        } catch (Exception e) {
            // 计数失败时按 1 处理：宁可多试几次，也不要直接丢掉订单
            log.warn("读取超时重试次数失败: orderId={}, err={}", orderId, e.getMessage());
            return 1L;
        }
    }

    private void clearAttempt(String orderId) {
        try {
            redisTemplate.delete(RedisKeys.ORDER_TIMEOUT_ATTEMPT + orderId);
        } catch (Exception e) {
            // 计数键有 1 小时 TTL，删不掉也会自动过期
            log.debug("清理超时重试计数失败: orderId={}, err={}", orderId, e.getMessage());
        }
    }
}