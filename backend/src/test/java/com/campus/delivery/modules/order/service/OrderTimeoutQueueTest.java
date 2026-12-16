package com.campus.delivery.modules.order.service;

import com.campus.delivery.common.config.SysConfigService;
import com.campus.delivery.common.constant.RedisKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 订单超时延时队列单元测试：时间窗口、入队/出队、失败重试与死信、到期抢占。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderTimeoutQueueTest {

    @Mock private StringRedisTemplate redisTemplate;
    @Mock private SysConfigService sysConfigService;
    @Mock private ZSetOperations<String, String> zSetOps;
    @Mock private ValueOperations<String, String> valueOps;

    @InjectMocks private OrderTimeoutQueue queue;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForZSet()).thenReturn(zSetOps);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(sysConfigService.getInt("order.auto.cancel.minutes", 15)).thenReturn(15);
    }

    @Test
    @DisplayName("超时时间窗口取配置值；≤0 视为关闭")
    void autoCancelMinutes() {
        when(sysConfigService.getInt("order.auto.cancel.minutes", 15)).thenReturn(20);
        assertThat(queue.autoCancelMinutes()).isEqualTo(20);

        when(sysConfigService.getInt("order.auto.cancel.minutes", 15)).thenReturn(0);
        assertThat(queue.autoCancelMinutes()).isZero();
    }

    @Test
    @DisplayName("入队：score = 当前时间 + 配置分钟数")
    void enqueue_setsDeadlineScore() {
        long before = System.currentTimeMillis();
        queue.enqueue("order-1");
        long after = System.currentTimeMillis();

        ArgumentCaptor<Double> score = ArgumentCaptor.forClass(Double.class);
        verify(zSetOps).add(eq(RedisKeys.ORDER_TIMEOUT_QUEUE), eq("order-1"), score.capture());
        assertThat(score.getValue()).isBetween((double) before + 15 * 60_000L,
                (double) after + 15 * 60_000L);
    }

    @Test
    @DisplayName("功能关闭（分钟数≤0）时不下单入队")
    void enqueue_disabled() {
        when(sysConfigService.getInt("order.auto.cancel.minutes", 15)).thenReturn(0);

        queue.enqueue("order-1");

        verify(zSetOps, never()).add(anyString(), anyString(), anyDouble());
    }

    @Test
    @DisplayName("Redis 异常不影响下单：入队失败只记日志")
    void enqueue_redisError_swallowed() {
        when(zSetOps.add(anyString(), anyString(), anyDouble())).thenThrow(new RuntimeException("redis down"));

        queue.enqueue("order-1");
    }

    @Test
    @DisplayName("出队：删除 ZSet 成员并清理重试计数")
    void remove_clearsAttempt() {
        queue.remove("order-1");

        verify(zSetOps).remove(RedisKeys.ORDER_TIMEOUT_QUEUE, "order-1");
        verify(redisTemplate).delete(RedisKeys.ORDER_TIMEOUT_ATTEMPT + "order-1");
    }

    @Test
    @DisplayName("出队异常被吞掉，不影响业务")
    void remove_redisError_swallowed() {
        when(zSetOps.remove(anyString(), any())).thenThrow(new RuntimeException("redis down"));

        queue.remove("order-1");
    }

    @Test
    @DisplayName("处理完成清理重试计数")
    void markProcessed() {
        queue.markProcessed("order-1");

        verify(redisTemplate).delete(RedisKeys.ORDER_TIMEOUT_ATTEMPT + "order-1");
    }

    @Test
    @DisplayName("失败回队：30 秒后再试")
    void requeue_withinLimit() {
        when(valueOps.increment(anyString())).thenReturn(1L);

        assertThat(queue.requeue("order-1")).isTrue();

        verify(zSetOps).add(eq(RedisKeys.ORDER_TIMEOUT_QUEUE), eq("order-1"), anyDouble());
        verify(redisTemplate).expire(eq(RedisKeys.ORDER_TIMEOUT_ATTEMPT + "order-1"), eq(1L), eq(TimeUnit.HOURS));
    }

    @Test
    @DisplayName("超过 5 次重试：进死信，交给对账兜底")
    void requeue_exceedLimit_goesDead() {
        when(valueOps.increment(anyString())).thenReturn(6L);

        assertThat(queue.requeue("order-1")).isFalse();

        verify(zSetOps).add(eq(RedisKeys.ORDER_TIMEOUT_DEAD), eq("order-1"), anyDouble());
        verify(zSetOps, never()).add(eq(RedisKeys.ORDER_TIMEOUT_QUEUE), anyString(), anyDouble());
    }

    @Test
    @DisplayName("重试计数读取失败：按第 1 次处理，宁可多试也不丢单")
    void requeue_countFailure_defaultsOne() {
        when(valueOps.increment(anyString())).thenThrow(new RuntimeException("redis down"));

        assertThat(queue.requeue("order-1")).isTrue();
        verify(zSetOps).add(eq(RedisKeys.ORDER_TIMEOUT_QUEUE), eq("order-1"), anyDouble());
    }

    @Test
    @DisplayName("回队写 Redis 失败：返回 false")
    void requeue_addFailure() {
        when(valueOps.increment(anyString())).thenReturn(1L);
        when(zSetOps.add(eq(RedisKeys.ORDER_TIMEOUT_QUEUE), anyString(), anyDouble()))
                .thenThrow(new RuntimeException("redis down"));

        assertThat(queue.requeue("order-1")).isFalse();
    }

    @Test
    @DisplayName("到期订单抢占：只有 ZREM 成功的实例才处理")
    void claimDue_onlyRemovedAreClaimed() {
        Set<String> due = new LinkedHashSet<>(List.of("o1", "o2", "o3"));
        when(zSetOps.rangeByScore(eq(RedisKeys.ORDER_TIMEOUT_QUEUE), anyDouble(), anyDouble(), anyLong(), anyLong()))
                .thenReturn(due);
        when(zSetOps.remove(RedisKeys.ORDER_TIMEOUT_QUEUE, "o1")).thenReturn(1L);
        when(zSetOps.remove(RedisKeys.ORDER_TIMEOUT_QUEUE, "o2")).thenReturn(0L);
        when(zSetOps.remove(RedisKeys.ORDER_TIMEOUT_QUEUE, "o3")).thenReturn(null);

        assertThat(queue.claimDue()).containsExactly("o1");
    }

    @Test
    @DisplayName("队列为空/扫描异常：返回空列表，不抛错")
    void claimDue_emptyAndError() {
        when(zSetOps.rangeByScore(anyString(), anyDouble(), anyDouble(), anyLong(), anyLong()))
                .thenReturn(null);
        assertThat(queue.claimDue()).isEmpty();

        when(zSetOps.rangeByScore(anyString(), anyDouble(), anyDouble(), anyLong(), anyLong()))
                .thenThrow(new RuntimeException("redis down"));
        assertThat(queue.claimDue(10)).isEmpty();
    }

    @Test
    @DisplayName("积压量与死信量：空值归零，异常返回 -1")
    void sizes() {
        when(zSetOps.zCard(RedisKeys.ORDER_TIMEOUT_QUEUE)).thenReturn(3L);
        when(zSetOps.zCard(RedisKeys.ORDER_TIMEOUT_DEAD)).thenReturn(null);

        assertThat(queue.size()).isEqualTo(3);
        assertThat(queue.deadSize()).isZero();

        when(zSetOps.zCard(anyString())).thenThrow(new RuntimeException("redis down"));
        assertThat(queue.size()).isEqualTo(-1);
        assertThat(queue.deadSize()).isEqualTo(-1);
    }

    @Test
    @DisplayName("死信写入失败不抛错")
    void deadLetterWriteFailure_swallowed() {
        when(valueOps.increment(anyString())).thenReturn(6L);
        doThrow(new RuntimeException("redis down"))
                .when(zSetOps).add(eq(RedisKeys.ORDER_TIMEOUT_DEAD), anyString(), anyDouble());

        assertThat(queue.requeue("order-1")).isFalse();
    }
}