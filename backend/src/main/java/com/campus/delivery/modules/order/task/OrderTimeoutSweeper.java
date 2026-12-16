package com.campus.delivery.modules.order.task;

import com.campus.delivery.modules.order.service.OrderService;
import com.campus.delivery.modules.order.service.OrderTimeoutQueue;
import com.campus.delivery.modules.task.service.TaskRegistry;
import com.campus.delivery.modules.task.support.TaskResult;
import com.campus.delivery.modules.task.support.TaskRunner;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 订单超时扫描任务。
 *
 * <p>每轮扫 Redis 延时队列，把「已到期且仍是待接单」的订单自动取消，
 * 回补库存并通知相关方。对应 {@code sys_config.order.auto.cancel.minutes}。
 *
 * <p>为什么不用为每个订单注册一个 {@code ScheduledExecutorService} 定时器：
 * 下单量大时定时器会堆积，且应用重启后全部丢失；Redis ZSet 天然持久化，
 * 重启后未处理的订单仍在队列里。
 *
 * <p><b>本轮加固（2026-12）</b>：
 * <ol>
 *   <li><b>循环排空</b>：一次扫描持续取批，直到取不满一批或超过 20 秒，
 *       不再「每分钟只处理 50 单」；</li>
 *   <li><b>失败回队</b>：取消订单抛异常时把订单放回队列重试（最多 5 次），
 *       超过进死信，不再出现「ZREM 成功但业务失败 → 订单永久卡住」；</li>
 *   <li><b>执行记录</b>：走 {@link TaskRunner} 统一落 {@code task_run_log}，
 *       管理端任务中心可见扫描量/取消量/耗时/错误。</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTimeoutSweeper {

    public static final String TASK_NAME = "order-timeout-sweep";
    private static final String TASK_TITLE = "订单超时未接单自动取消";
    private static final String TASK_SCHEDULE = "每 30 秒";
    private static final String TASK_DESC = "扫描 Redis 延时队列，把超时仍未接单的订单自动取消、回补库存并退款；"
            + "失败自动回队重试，连续失败进死信，由兜底对账任务按数据库状态补处理。";

    /** 一轮扫描最多跑多久（防止订单海量时单次任务占满调度线程） */
    private static final long MAX_ROUND_MS = 20_000L;

    private final OrderTimeoutQueue queue;
    private final OrderService orderService;
    private final TaskRunner taskRunner;
    private final TaskRegistry taskRegistry;

    @PostConstruct
    public void register() {
        taskRegistry.register(TASK_NAME, TASK_TITLE, TASK_SCHEDULE, TASK_DESC, this::execute);
    }

    /** 定时扫描（fixedDelay：上一次执行完再等一个间隔，避免任务叠加） */
    @Scheduled(fixedDelayString = "${campus.order.timeout-scan-ms:30000}",
            initialDelayString = "${campus.order.timeout-scan-initial-delay-ms:30000}")
    public void scheduledSweep() {
        execute(false);
    }

    /**
     * 执行一次扫描。
     *
     * @param force 管理端手动触发时为 true（忽略开关）
     */
    private TaskResult execute(boolean force) {
        return taskRunner.run(TASK_NAME, TASK_TITLE, force ? "MANUAL" : "CRON", force, this::sweepInternal);
    }

    /**
     * 管理端手动触发入口，保持旧接口字段兼容。
     *
     * <p>{@code AdminOrderOpsController#sweepTimeout} 一直调用这个方法，
     * 这里仍然返回 {@code scanned / cancelled / queueSize / enabled / autoCancelMinutes}
     * 这五个字段，前端不需要改。
     */
    public Map<String, Object> sweep() {
        TaskResult result = execute(true);
        int minutes = queue.autoCancelMinutes();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("autoCancelMinutes", minutes);
        map.put("scanned", result.getScanned());
        map.put("cancelled", result.getAffected());
        map.put("queueSize", queue.size());
        map.put("deadSize", queue.deadSize());
        map.put("enabled", minutes > 0);
        map.put("message", result.getMessage());
        return map;
    }

    /** 真正的扫描逻辑：循环取批 → 逐单取消 → 失败回队 */
    private TaskResult sweepInternal() {
        int minutes = queue.autoCancelMinutes();
        if (minutes <= 0) {
            return TaskResult.empty("自动取消已关闭（order.auto.cancel.minutes <= 0）");
        }

        long start = System.currentTimeMillis();
        int scanned = 0;
        int cancelled = 0;
        int failed = 0;

        while (System.currentTimeMillis() - start < MAX_ROUND_MS) {
            List<String> due = queue.claimDue(OrderTimeoutQueue.CLAIM_BATCH);
            if (due.isEmpty()) {
                break;
            }
            scanned += due.size();
            for (String orderId : due) {
                try {
                    boolean done = orderService.systemCancelIfPending(orderId,
                            "超时 " + minutes + " 分钟未接单，系统自动取消");
                    if (done) {
                        cancelled++;
                        log.info("订单超时自动取消: orderId={}", orderId);
                    }
                    // 无论是否真的取消（商户可能刚接单），都清掉重试计数
                    queue.markProcessed(orderId);
                } catch (Exception e) {
                    failed++;
                    boolean requeued = queue.requeue(orderId);
                    log.warn("取消超时订单失败，{}: orderId={}, err={}",
                            requeued ? "已回队重试" : "已进死信等待对账兜底", orderId, e.getMessage());
                }
            }
            if (due.size() < OrderTimeoutQueue.CLAIM_BATCH) {
                break;
            }
        }

        String message = "扫描 " + scanned + " 单，取消 " + cancelled + " 单"
                + (failed > 0 ? "，失败 " + failed + " 单（已回队/进死信）" : "")
                + "，队列剩余 " + queue.size() + "，死信 " + queue.deadSize();
        return TaskResult.of(scanned, cancelled, message);
    }
}