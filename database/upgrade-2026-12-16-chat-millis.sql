-- 聊天消息时间精度改为毫秒。
-- 背景：chat_message.create_time 原来只有秒精度，同一秒内多条消息（如系统消息 + 用户消息）
-- 排序不稳定，刷新后顺序可能翻转。schema.sql 里本来就是 DATETIME(3)，线上表由
-- chat_message.sql 建出来时退成了 DATETIME，这里补齐。
ALTER TABLE chat_message
    MODIFY COLUMN create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '发送时间（毫秒，保证同秒消息顺序）';
