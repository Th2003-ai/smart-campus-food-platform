package com.campus.delivery.modules.cart.task;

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

/**
 * 僵尸购物车清理。
 *
 * <p>补的漏洞：{@code cart_item} 只在「下单成功」时被清空。用户加购后不下单、
 * 换设备、长期不登录，这些行会一直留在库里，日积月累拖慢按 userId 的查询，
 * 也让「加购转化率」这类指标失真。
 *
 * <p>清理口径：{@code update_time} 超过 30 天未变化即删除。购物车本身是临时数据，
 * 删掉对用户无实质影响（下次加购会重新生成）；如需保留更久，调整
 * {@code campus.cart.expire-days}。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CartCleanupTask {

    public static final String TASK_NAME = "cart-expired-cleanup";
    private static final String TASK_TITLE = "僵尸购物车清理";
    private static final String TASK_SCHEDULE = "每天 04:10";
    private static final String TASK_DESC = "删除超过 30 天没有变动的 cart_item，避免临时数据无限累积拖慢查询。";

    private final JdbcTemplate jdbcTemplate;
    private final TaskRunner taskRunner;
    private final TaskRegistry taskRegistry;

    /** 多少天没变动算僵尸数据 */
    @Value("${campus.cart.expire-days:30}")
    private int expireDays;

    @PostConstruct
    public void register() {
        taskRegistry.register(TASK_NAME, TASK_TITLE, TASK_SCHEDULE, TASK_DESC, this::execute);
    }

    /** 每天凌晨 4:10 执行（学生点夜宵的高峰已过，数据库压力最小） */
    @Scheduled(cron = "${campus.cart.cleanup-cron:0 10 4 * * ?}")
    public void scheduledRun() {
        execute(false);
    }

    private TaskResult execute(boolean force) {
        return taskRunner.run(TASK_NAME, TASK_TITLE, force ? "MANUAL" : "CRON", force, this::cleanup);
    }

    private TaskResult cleanup() {
        int days = expireDays;
        if (days <= 0) {
            return TaskResult.empty("僵尸购物车清理已关闭（campus.cart.expire-days <= 0）");
        }
        try {
            long before = count();
            int deleted = jdbcTemplate.update(
                    "DELETE FROM cart_item WHERE update_time < DATE_SUB(NOW(), INTERVAL ? DAY)", days);
            String message = "删除 " + deleted + " 条超过 " + days + " 天未变动的购物车记录（清理前共 " + before + " 条）";
            return TaskResult.of((int) Math.min(before, Integer.MAX_VALUE), deleted, message);
        } catch (Exception e) {
            log.error("清理僵尸购物车失败: {}", e.getMessage());
            return TaskResult.empty("清理失败：" + e.getMessage());
        }
    }

    private long count() {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM cart_item", Long.class);
        return value == null ? 0L : value;
    }
}