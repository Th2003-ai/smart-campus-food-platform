-- =====================================================================
-- 聊天已读位点：用于计算未读数
--
-- 未读数 = 该会话中 create_time > last_read_time 且不是自己发的消息数
-- 每个用户每个会话一行；没有记录时视为全部未读。
-- 可重复执行。
-- =====================================================================
USE campus_ai_delivery;

CREATE TABLE IF NOT EXISTS chat_read (
    id             VARCHAR(32) NOT NULL COMMENT '主键',
    user_id        VARCHAR(32) NOT NULL COMMENT '用户ID',
    room_id        VARCHAR(64) NOT NULL COMMENT '会话ID：订单ID 或 SUPPORT:{userId}',
    last_read_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最后已读时间',
    update_time    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_room (user_id, room_id),
    KEY idx_room (room_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='聊天已读位点表';
