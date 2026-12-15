-- ============================================================================
-- 聊天数据日常维护：体检 / 清理孤儿数据 / 历史消息归档
-- 用法：先跑【一、体检】看结果；确认无误再跑【二、清理】；需要瘦身再跑【三、归档】。
-- ============================================================================
USE campus_ai_delivery;

-- ---------------------------------------------------------------------------
-- 一、体检（只读，随时可跑）
-- ---------------------------------------------------------------------------

-- 1. 各会话消息量 Top 10（看谁在真实使用）
SELECT order_id,
       CASE
         WHEN order_id LIKE 'SUPPORT:%' THEN '客服会话'
         WHEN order_id LIKE 'GRP:%' THEN '群聊'
         ELSE '订单群聊'
       END AS room_type,
       COUNT(*) AS msg_count,
       MIN(create_time) AS first_time,
       MAX(create_time) AS last_time
FROM chat_message
GROUP BY order_id
ORDER BY msg_count DESC
LIMIT 10;

-- 2. 孤儿消息：会话既不是客服/群聊，订单也已不存在
SELECT m.id, m.order_id, m.from_role, m.content, m.create_time
FROM chat_message m
LEFT JOIN orders o ON o.id = m.order_id
WHERE m.order_id NOT LIKE 'SUPPORT:%'
  AND m.order_id NOT LIKE 'GRP:%'
  AND o.id IS NULL
LIMIT 50;

-- 3. 孤儿已读：会话没有任何消息，或订单已不存在
SELECT r.id, r.user_id, r.room_id, r.last_read_time
FROM chat_read r
LEFT JOIN orders o ON o.id = r.room_id
WHERE r.room_id NOT LIKE 'SUPPORT:%'
  AND r.room_id NOT LIKE 'GRP:%'
  AND o.id IS NULL
LIMIT 50;

-- 4. 空客服会话（有 chat_session 但没有消息）
SELECT s.room_id, s.assignee_id, s.status, s.update_time
FROM chat_session s
LEFT JOIN chat_message m ON m.order_id = s.room_id
WHERE m.id IS NULL;

-- 5. 消息类型分布（应只有 1/2/3）
SELECT msg_type, COUNT(*) AS cnt
FROM chat_message
GROUP BY msg_type;

-- 6. 撤回消息里 content 未清空的（不规范数据）
SELECT id, order_id, content, create_time
FROM chat_message
WHERE recalled = 1
  AND CHAR_LENGTH(content) > 0
LIMIT 20;

-- ---------------------------------------------------------------------------
-- 二、清理（幂等；建议先备份 chat_message / chat_read）
-- ---------------------------------------------------------------------------

-- 删孤儿消息（订单已删且不是客服/群聊会话）
DELETE m FROM chat_message m
LEFT JOIN orders o ON o.id = m.order_id
WHERE m.order_id NOT LIKE 'SUPPORT:%'
  AND m.order_id NOT LIKE 'GRP:%'
  AND o.id IS NULL;

-- 删孤儿已读
DELETE r FROM chat_read r
LEFT JOIN orders o ON o.id = r.room_id
WHERE r.room_id NOT LIKE 'SUPPORT:%'
  AND r.room_id NOT LIKE 'GRP:%'
  AND o.id IS NULL;

-- 删空客服会话
DELETE s FROM chat_session s
LEFT JOIN chat_message m ON m.order_id = s.room_id
WHERE m.id IS NULL;

-- 撤回消息清空正文（保持"已撤回"占位）
UPDATE chat_message
SET content = ''
WHERE recalled = 1
  AND CHAR_LENGTH(content) > 0;

-- ---------------------------------------------------------------------------
-- 三、归档（可选，先确认再执行）
--   热表只留在途订单会话；已完成订单 30 天前的消息搬到归档表。
--   演示环境数据量小，一般不需要；生产环境建议挂定时任务每周跑一次。
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS chat_message_archive LIKE chat_message;

-- 预览将归档的条数
SELECT COUNT(*) AS archive_rows
FROM chat_message m
JOIN orders o ON o.id = m.order_id
WHERE o.order_status IN (4, 5)
  AND m.create_time < DATE_SUB(NOW(), INTERVAL 30 DAY);

-- 搬数据（执行后再删热表）
-- INSERT INTO chat_message_archive
-- SELECT m.* FROM chat_message m
-- JOIN orders o ON o.id = m.order_id
-- WHERE o.order_status IN (4, 5)
--   AND m.create_time < DATE_SUB(NOW(), INTERVAL 30 DAY);
--
-- DELETE m FROM chat_message m
-- JOIN orders o ON o.id = m.order_id
-- WHERE o.order_status IN (4, 5)
--   AND m.create_time < DATE_SUB(NOW(), INTERVAL 30 DAY);
