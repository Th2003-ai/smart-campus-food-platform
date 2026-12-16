package com.campus.delivery.modules.chat.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 聊天消息归档：把老消息搬进 {@code chat_message_archive} 再从主表删掉。
 *
 * <p>主表只保留近 {@code campus.chat.archive-days} 天（默认 30），订单群聊查历史仍然看得到较新的消息，
 * 又不会让 chat_message 无限膨胀。归档表结构与主表一致，出事能回捞。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatMaintenanceService {

    private static final String COLUMNS =
            "id, order_id, from_user_id, from_role, from_user_name, msg_type, content, recalled, create_time";

    private final JdbcTemplate jdbcTemplate;

    @Value("${campus.chat.archive-days:30}")
    private int archiveDays;

    /** 每天凌晨 3:30 跑一次 */
    @Scheduled(cron = "${campus.chat.archive-cron:0 30 3 * * ?}")
    public void archive() {
        if (archiveDays <= 0) {
            return;
        }
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS chat_message_archive LIKE chat_message");
            // 旧归档表可能是没加发送人昵称之前建的，补一列（重复执行报错忽略）
            try {
                jdbcTemplate.execute("ALTER TABLE chat_message_archive ADD COLUMN from_user_name VARCHAR(64) "
                        + "NOT NULL DEFAULT '' COMMENT '发送人显示名快照' AFTER from_role");
            } catch (Exception ignore) {
                // 列已存在
            }
            int moved = jdbcTemplate.update(
                    "INSERT INTO chat_message_archive (" + COLUMNS + ") SELECT " + COLUMNS
                            + " FROM chat_message WHERE create_time < DATE_SUB(NOW(), INTERVAL ? DAY)", archiveDays);
            if (moved > 0) {
                int removed = jdbcTemplate.update(
                        "DELETE FROM chat_message WHERE create_time < DATE_SUB(NOW(), INTERVAL ? DAY)", archiveDays);
                log.info("聊天消息归档完成：归档 {} 条，清理 {} 条（保留近 {} 天）", moved, removed, archiveDays);
            }
        } catch (Exception e) {
            log.warn("聊天消息归档失败: {}", e.getMessage());
        }
    }
}
