package com.campus.delivery.modules.order.task;

import com.campus.delivery.modules.order.service.OrderService;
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
 * 「配送中」订单超时自动完结。
 *
 * <p>填补的漏洞：订单进入「配送中」后，状态机只允许骑手点「送达」才能到「已完成」。
 * 骑手漏点、手机没电、临时离职，订单就会永久停在「配送中」：
 * 学生端看不到完成、不能评价，商户端营业额统计也永远少一单。
 *
 * <p>判据是 {@code orders.update_time}（状态每次流转都会更新），
 * 默认超过 2 小时未变更即视为「已送达但忘了点」，由系统补一次完结。
 * 阈值可通过 {@code campus.order.auto-finish-hours} 调整。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeliveryAutoFinishTask {

    public static final String TASK_NAME = "delivery-auto-finish";
    private static final String TASK_TITLE = "配送中超时自动完结";
    private static final String TASK_SCHEDULE = "每 30 分钟";
    private static final String TASK_DESC = "把长时间停在「配送中」的订单自动完结，"
            + "兜住骑手漏点「送达」导致订单卡死、学生无法评价的问题。";

    /** 单次最多处理量 */
    private static final int LIMIT = 100;

    private final JdbcTemplate jdbcTemplate;
    private final OrderService orderService;
    private final TaskRunner taskRunner;
    private final TaskRegistry taskRegistry;

    /** 超过多少小时未变更视为「送达未确认」 */
    @Value("${campus.order.auto-finish-hours:2}")
    private int autoFinishHours;

    @PostConstruct
    public void register() {
        taskRegistry.register(TASK_NAME, TASK_TITLE, TASK_SCHEDULE, TASK_DESC, this::execute);
    }

    @Scheduled(fixedDelayString = "${campus.order.auto-finish-scan-ms:1800000}",
            initialDelayString = "${campus.order.auto-finish-initial-delay-ms:300000}")
    public void scheduledRun() {
        execute(false);
    }

    private TaskResult execute(boolean force) {
        return taskRunner.run(TASK_NAME, TASK_TITLE, force ? "MANUAL" : "CRON", force, this::sweep);
    }

    private TaskResult sweep() {
        int hours = autoFinishHours;
        if (hours <= 0) {
            return TaskResult.empty("配送超时自动完结已关闭（campus.order.auto-finish-hours <= 0）");
        }

        List<String> overdue;
        try {
            overdue = jdbcTemplate.queryForList(
                    "SELECT id FROM orders WHERE order_status = 3 "
                            + "AND update_time < DATE_SUB(NOW(), INTERVAL ? HOUR) "
                            + "ORDER BY update_time ASC LIMIT ?",
                    String.class, hours, LIMIT);
        } catch (Exception e) {
            log.error("查询配送中超时订单失败: {}", e.getMessage());
            return TaskResult.empty("查询失败：" + e.getMessage());
        }
        if (overdue.isEmpty()) {
            return TaskResult.of(0, 0, "没有需要自动完结的配送中订单");
        }

        int finished = 0;
        int failed = 0;
        for (String orderId : overdue) {
            try {
                if (orderService.systemFinishIfDelivering(orderId,
                        "配送超时 " + hours + " 小时未确认送达，系统自动完结")) {
                    finished++;
                }
            } catch (Exception e) {
                failed++;
                log.warn("配送超时自动完结失败: orderId={}, err={}", orderId, e.getMessage());
            }
        }
        String message = "扫描 " + overdue.size() + " 单，自动完结 " + finished + " 单"
                + (failed > 0 ? "，失败 " + failed + " 单" : "");
        return TaskResult.of(overdue.size(), finished, message);
    }
}