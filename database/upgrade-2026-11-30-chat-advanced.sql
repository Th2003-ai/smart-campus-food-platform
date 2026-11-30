-- =====================================================================
-- 聊天增强：撤回 / 客服转接 / 满意度
-- 可重复执行
-- =====================================================================
USE campus_ai_delivery;

-- 消息撤回标记（内容清空，保留记录用于占位展示）
ALTER TABLE chat_message
    ADD COLUMN recalled TINYINT NOT NULL DEFAULT 0 COMMENT '是否撤回：0否 1是';

-- 客服会话分配（转接）
CREATE TABLE IF NOT EXISTS chat_session (
    room_id     VARCHAR(64) NOT NULL COMMENT '客服会话ID',
    assignee_id VARCHAR(32)          DEFAULT NULL COMMENT '当前负责人（管理员ID）',
    status      TINYINT     NOT NULL DEFAULT 0 COMMENT '0进行中 1已结束',
    update_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (room_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='客服会话分配表';

-- 满意度评价（每个客服会话一条）
CREATE TABLE IF NOT EXISTS chat_satisfaction (
    room_id     VARCHAR(64)  NOT NULL COMMENT '客服会话ID',
    user_id     VARCHAR(32)  NOT NULL COMMENT '评价人',
    score       TINYINT      NOT NULL COMMENT '1-5 星',
    comment     VARCHAR(255)          DEFAULT NULL COMMENT '评价内容',
    create_time DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (room_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='客服满意度评价表';
