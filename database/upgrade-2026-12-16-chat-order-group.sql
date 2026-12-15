-- ============================================================================
-- 外卖式订单群聊：系统消息（下单/接单/配送/送达）+ 客服介入 + 手机号打码
-- 兼容 MySQL 8.0，可重复执行（索引/权限都做了存在性判断）
-- ============================================================================
USE campus_ai_delivery;

-- 1) 消息表：支持 msgType=3 系统消息，发送人角色增加 SYSTEM
ALTER TABLE chat_message
  MODIFY COLUMN msg_type tinyint NOT NULL DEFAULT 1
    COMMENT '消息类型：1文本 2图片 3系统',
  MODIFY COLUMN from_role varchar(20) NOT NULL
    COMMENT '发送人角色：STUDENT/MERCHANT/RIDER/ADMIN/SYSTEM',
  MODIFY COLUMN order_id varchar(64) NOT NULL
    COMMENT '会话ID：订单ID / SUPPORT:{userId} / GRP:{groupId}';

-- 2) 按发送人查（撤回、审计用），已存在则跳过
SET @idx_exists := (
  SELECT COUNT(*) FROM information_schema.statistics
  WHERE table_schema = DATABASE()
    AND table_name = 'chat_message'
    AND index_name = 'idx_msg_from_user');
SET @ddl := IF(@idx_exists = 0,
  'ALTER TABLE chat_message ADD KEY idx_msg_from_user (from_user_id)',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3) 权限：管理端订单群聊列表（AuthInterceptor 按 module.method 校验）
INSERT IGNORE INTO sys_group_priv (group_id, module, method, data_scope)
VALUES ('GADMIN', 'chat', 'orderRooms', 'ALL');

-- 4) 系统消息不参与未读：历史系统消息（若有）保持原样，新消息写入时已排除
--    如需给已有会话补一条"历史消息"提示，可手工执行，例如：
--    INSERT INTO chat_message (id, order_id, from_user_id, from_role, msg_type, content, create_time)
--    VALUES (REPLACE(UUID(), '-', ''), '订单ID', 'SYSTEM', 'SYSTEM', 3, '订单已归档', NOW());
