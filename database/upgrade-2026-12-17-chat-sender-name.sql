-- 聊天消息补齐：发送人显示名快照 + 归档表
-- 用法：mysql -uroot -p campus_ai_delivery < upgrade-2026-12-17-chat-sender-name.sql
-- 说明：from_user_name 记录发送当时的昵称，用户改名不影响历史消息展示。

ALTER TABLE chat_message
    ADD COLUMN from_user_name VARCHAR(64) NOT NULL DEFAULT '' COMMENT '发送人显示名快照' AFTER from_role;

-- 存量消息回填（按当前昵称，取不到用用户名；系统消息固定「系统」）
UPDATE chat_message m
    JOIN sys_user u ON u.id = m.from_user_id
SET m.from_user_name = IF(u.nickname IS NULL OR u.nickname = '', u.username, u.nickname)
WHERE m.from_user_name = '';

UPDATE chat_message SET from_user_name = '系统' WHERE from_user_id = 'SYSTEM' AND from_user_name = '';

-- 归档表（定时任务也会自动建，这里先建好便于人工核查）
CREATE TABLE IF NOT EXISTS chat_message_archive LIKE chat_message;
