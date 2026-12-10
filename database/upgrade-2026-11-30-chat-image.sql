-- =====================================================================
-- 聊天消息类型：1 文本 / 2 图片
-- 图片消息的 content 存文件ID（复用文件模块的上传结果）
-- 可重复执行
-- =====================================================================
USE campus_ai_delivery;

ALTER TABLE chat_message
    ADD COLUMN msg_type TINYINT NOT NULL DEFAULT 1 COMMENT '消息类型：1文本 2图片' AFTER from_role;
