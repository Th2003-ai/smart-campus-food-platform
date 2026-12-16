package com.campus.delivery.modules.order.task;

import com.campus.delivery.modules.order.service.OrderService;
import com.campus.delivery.modules.order.service.OrderTimeoutQueue;
import com.campus.delivery.modules.task.service.TaskRegistry;
import com.campus.delivery.modules.task.support.TaskResult;
import com.campus.delivery.modules.task.support.TaskRunner;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 订单超时未接单的「兜底对账」任务。
 *
 * <p>为什么在 Redis 延时队列之外还要有它：延时队列再稳，也有三种天然漏单场景 ——
 * <ol>
 *   <li>下单时 Redis 抖动，{@code enqueue} 只打日志没入队；</li>
 *   <li>Redis 未开启持久化 / 被 flush / 迁移实例，队列直接清空；</li>
 *   <li>{@code order.auto.cancel.minutes} 从 0 改成 15，之前的历史在途订单从未入队。</li>
 * </ol>
 *
 * <p>所以这里按数据库的权威状态再扫一遍：{@code order_status = 0 且 create_time 早于阈值}。
 * 用 {@code (order_status, create_time)} 索引，扫的是小集合，不会随历史订单线性变慢。
 * 处理路径与延时队列完全一致（{@code systemCancelIfPending}），不会重复取消。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTimeoutReconcileTask {

    public static final String TASK_NAME = "order-timeout-reconcile";
    private static final String TASK_TITLE = "超时未接单兜底对账";
    private static final String TASK_SCHEDULE = "每 10 分钟";
    private static final String TASK_DESC = "按数据库状态补扫「超时仍未接单」的订单，"
            + "兜住 Redis 入队失败、队列丢失、配置后开启等漏单场景；与延时队列共用同一套取消逻辑。";

    /** 单次最多处理多少单，避免一次任务把数据库压住 */
    private static final int LIMIT = 200;

    private final JdbcTemplate jdbcTemplate;
    private final OrderTimeoutQueue queue;
    private final OrderService orderService;
    private final TaskRunner taskRunner;
    private final TaskRegistry taskRegistry;

    /** 对账可以单独关掉（例如已知 Redis 队列正常、想减少一次扫描） */
    @Value("${campus.order.reconcile-enabled:true}")
    private boolean reconcileEnabled;

    @PostConstruct
    public void register() {
        taskRegistry.register(TASK_NAME, TASK_TITLE, TASK_SCHEDULE, TASK_DESC, this::execute);
    }

    @Scheduled(fixedDelayString = "${campus.order.timeout-reconcile-ms:600000}",
            initialDelayString = "${campus.order.timeout-reconcile-initial-delay-ms:120000}")
    public void scheduledRun() {
        execute(false);
    }

    private TaskResult execute(boolean force) {
        return taskRunner.run(TASK_NAME, TASK_TITLE, force ? "MANUAL" : "CRON", force, this::reconcile);
    }

    private TaskResult reconcile() {
        if (!reconcileEnabled) {
            return TaskResult.empty("兜底对账已关闭（campus.order.reconcile-enabled=false）");
        }
        int minutes = queue.autoCancelMinutes();
        if (minutes <= 0) {
            return TaskResult.empty("自动取消已关闭（order.auto.cancel.minutes <= 0）");
        }

        List<String> overdue;
        try {
            // 只查「待接单 + 已超时」的小集合；orders 上没有 deleted 字段，用状态表达取消
            overdue = jdbcTemplate.queryForList(
                    "SELECT id FROM orders WHERE order_status = 0 "
                            + "AND create_time < DATE_SUB(NOW(), INTERVAL ? MINUTE) "
                            + "ORDER BY create_time ASC LIMIT ?",
                    String.class, minutes, LIMIT);
        } catch (Exception e) {
            log.error("兜底对账查询失败: {}", e.getMessage());
            return TaskResult.empty("查询失败：" + e.getMessage());
        }

        if (overdue.isEmpty()) {
            return TaskResult.of(0, 0, "没有需要兜底的超时订单");
        }

        int cancelled = 0;
        int failed = 0;
        for (String orderId : overdue) {
            try {
                if (orderService.systemCancelIfPending(orderId,
                        "超时 " + minutes + " 分钟未接单，系统对账补偿取消")) {
                    cancelled++;
                    queue.remove(orderId);
                }
            } catch (Exception e) {
                failed++;
                log.warn("兜底取消失败: orderId={}, err={}", orderId, e.getMessage());
            }
        }
        String message = "扫描 " + overdue.size() + " 单，补偿取消 " + cancelled + " 单"
                + (failed > 0 ? "，失败 " + failed + " 单（下一轮继续）" : "");
        return TaskResult.of(overdue.size(), cancelled, message);
    }
}