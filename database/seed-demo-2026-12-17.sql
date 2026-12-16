-- =====================================================================
-- 演示数据补齐（2026-12-17）
--
-- 解决的「空窗口」：
--   1. 店铺/商家评价只有 1 条  → 补 6 条评价 + 标签云 + 评价图
--   2. 客服会话没有满意度      → 补 2 条满意度
--   3. 商家「待接单/备餐中/待取餐」和骑手大厅各只有 1 单 → 各补几单
--
-- 可重复执行（INSERT IGNORE + 固定派生主键），不会重复插入。
-- 前置：先跑 schema.sql / data.sql（演示学生 20210001、店铺 SH..01、菜品 DI..01-04 都在）。
-- 用法：mysql -uroot -p campus_ai_delivery --default-character-set=utf8mb4 < 本文件
-- =====================================================================
USE campus_ai_delivery;

-- ---------------------------------------------------------------------
-- 1) 历史评价：把「已完成但没评价」的订单按时间倒序取 6 单补上
-- ---------------------------------------------------------------------
CREATE TEMPORARY TABLE seed_review_map (
    rn      INT PRIMARY KEY,
    taste   TINYINT      NOT NULL,
    svc     TINYINT      NOT NULL,
    dlv     TINYINT      NOT NULL,
    content VARCHAR(500) NOT NULL,
    tags    VARCHAR(200) NOT NULL,
    sent    TINYINT      NOT NULL COMMENT '0差评 1中评 2好评',
    reply   VARCHAR(500) DEFAULT NULL
);

INSERT INTO seed_review_map (rn, taste, svc, dlv, content, tags, sent, reply) VALUES
(1, 5, 5, 5, '分量足、出餐快，盖饭的饭是现蒸的，很香。', '口味好,分量足', 2, NULL),
(2, 4, 5, 4, '味道不错，就是高峰期等了快二十分钟。', '口味好,出餐慢', 1,
    '高峰期出餐确实紧张，已经加了一个灶位，抱歉久等～'),
(3, 5, 4, 5, '阿姨手不抖，菜量实在，学生党很满意。', '分量足,性价比高', 2, NULL),
(4, 3, 4, 4, '今天的青菜有点咸，其他都还行。', '偏咸', 0,
    '收到，已提醒后厨少放盐，谢谢反馈！'),
(5, 5, 5, 5, '随机点的一家，结果意外好吃，番茄牛腩很入味。', '口味好,值得推荐', 2, NULL),
(6, 4, 4, 5, '配送很快，骑手小哥很礼貌。', '配送快,服务好', 2, NULL);

INSERT IGNORE INTO review
(id, order_id, user_id, shop_id, rider_id, taste_score, service_score, delivery_score,
 content, is_anonymous, ai_tags, sentiment, ai_model_version, ai_analyze_time,
 merchant_reply, reply_time, create_time)
SELECT MD5(CONCAT('seed-review-', o.id)), o.id, o.user_id, o.shop_id, o.rider_id,
       m.taste, m.svc, m.dlv, m.content,
       IF(m.rn = 6, 1, 0),
       m.tags, m.sent, 'dashscope-qwen:qwen-plus',
       DATE_ADD(o.finish_time, INTERVAL 20 MINUTE),
       m.reply,
       IF(m.reply IS NULL, NULL, DATE_ADD(o.finish_time, INTERVAL 2 HOUR)),
       DATE_ADD(o.finish_time, INTERVAL 15 MINUTE)
FROM (
    SELECT o.*, ROW_NUMBER() OVER (ORDER BY o.finish_time DESC) rn
    FROM orders o
    LEFT JOIN review r ON r.order_id = o.id
    WHERE o.order_status = 4 AND r.id IS NULL
) o
JOIN seed_review_map m ON m.rn = o.rn;

-- ---------------------------------------------------------------------
-- 2) 评价标签（AI 标签聚合页的数据源）：每条评价取前两个标签
-- ---------------------------------------------------------------------
INSERT IGNORE INTO review_tag (id, review_id, shop_id, tag_name, tag_type, sentiment)
SELECT MD5(CONCAT('seed-tag-a-', r.id)), r.id, r.shop_id,
       SUBSTRING_INDEX(r.ai_tags, ',', 1),
       CASE SUBSTRING_INDEX(r.ai_tags, ',', 1)
            WHEN '出餐慢' THEN 'SPEED'
            WHEN '配送快' THEN 'SERVICE'
            WHEN '偏咸'   THEN 'TASTE'
            ELSE 'TASTE' END,
       IF(r.sentiment = 0, 0, 2)
FROM review r
WHERE r.id IN (SELECT MD5(CONCAT('seed-review-', o.id)) FROM orders o);

INSERT IGNORE INTO review_tag (id, review_id, shop_id, tag_name, tag_type, sentiment)
SELECT MD5(CONCAT('seed-tag-b-', r.id)), r.id, r.shop_id,
       SUBSTRING_INDEX(SUBSTRING_INDEX(r.ai_tags, ',', 2), ',', -1),
       'SERVICE',
       IF(r.sentiment = 0, 0, 2)
FROM review r
WHERE r.id IN (SELECT MD5(CONCAT('seed-review-', o.id)) FROM orders o)
  AND r.ai_tags LIKE '%,%';

-- ---------------------------------------------------------------------
-- 3) 评价配图：挑两条评价挂上现有菜品的成品图
-- ---------------------------------------------------------------------
INSERT IGNORE INTO review_image (id, review_id, url, sort)
SELECT MD5(CONCAT('seed-rimg-a-', r.id)), r.id,
       '/api/static/dishes/DI0000000000000000000000000005.jpg', 0
FROM review r
WHERE r.ai_tags = '口味好,分量足'
LIMIT 1;

INSERT IGNORE INTO review_image (id, review_id, url, sort)
SELECT MD5(CONCAT('seed-rimg-b-', r.id)), r.id,
       '/api/static/dishes/DI0000000000000000000000000006.jpg', 0
FROM review r
WHERE r.ai_tags = '分量足,性价比高'
LIMIT 1;

-- ---------------------------------------------------------------------
-- 4) 客服满意度：取最近两个已结束的客服会话
-- ---------------------------------------------------------------------
INSERT IGNORE INTO chat_satisfaction (room_id, user_id, score, comment)
SELECT cs.room_id, u.id, 5, '客服回复很快，问题一次就解决了'
FROM chat_session cs
JOIN sys_user u ON u.username = '20210001'
WHERE cs.status = 1
ORDER BY cs.update_time DESC
LIMIT 1;

INSERT IGNORE INTO chat_satisfaction (room_id, user_id, score, comment)
SELECT cs.room_id, u.id, 4, '处理得挺快，就是排队稍微久了点'
FROM chat_session cs
JOIN sys_user u ON u.username = '20210001'
WHERE cs.status = 0 AND cs.room_id NOT IN (SELECT room_id FROM chat_satisfaction)
ORDER BY cs.update_time DESC
LIMIT 1;

-- ---------------------------------------------------------------------
-- 5) 在途订单：让商家三个 Tab 和骑手大厅都不是空的
--    待接单 1 单、备餐中 1 单、待取餐 2 单
-- ---------------------------------------------------------------------
INSERT IGNORE INTO orders
(id, order_no, user_id, shop_id, rider_id, goods_amount, delivery_fee, total_amount,
 pay_type, pay_status, pay_time, order_status, delivery_type, receiver, receiver_phone,
 address, remark, pickup_code, expect_time, create_time)
VALUES
('SD0000000000000000000000000001', 'OD202612171201000001',
 'U000000000000000000000000000001', 'SH0000000000000000000000000001', NULL,
 26.00, 0.00, 26.00, 1, 1, '2026-12-17 12:01:00', 0, 1,
 '演示学生', '13800000001', '主校区 8号宿舍楼 302室', '不要香菜', NULL, '2026-12-17 12:11:00', '2026-12-17 12:01:00'),
('SD0000000000000000000000000002', 'OD202612171202000002',
 'U000000000000000000000000000001', 'SH0000000000000000000000000001', NULL,
 21.00, 0.00, 21.00, 1, 1, '2026-12-17 12:02:00', 1, 1,
 '演示学生', '13800000001', '主校区 8号宿舍楼 302室', NULL, NULL, '2026-12-17 12:12:00', '2026-12-17 12:02:00'),
('SD0000000000000000000000000003', 'OD202612171203000003',
 'U000000000000000000000000000001', 'SH0000000000000000000000000001', NULL,
 30.00, 0.00, 30.00, 1, 1, '2026-12-17 12:03:00', 2, 1,
 '演示学生', '13800000001', '主校区 8号宿舍楼 302室', '少辣', '31258', '2026-12-17 12:13:00', '2026-12-17 12:03:00'),
('SD0000000000000000000000000004', 'OD202612171204000004',
 'U000000000000000000000000000001', 'SH0000000000000000000000000001', NULL,
 19.00, 0.00, 19.00, 1, 1, '2026-12-17 12:04:00', 2, 1,
 '演示学生', '13800000001', '主校区 11号宿舍楼 507室', NULL, '94317', '2026-12-17 12:14:00', '2026-12-17 12:04:00');

INSERT IGNORE INTO order_item (id, order_id, dish_id, dish_name, price, quantity)
SELECT MD5(CONCAT('seed-item-1-', d.id)), 'SD0000000000000000000000000001',
       d.id, d.dish_name, d.price, 1
FROM dish d WHERE d.id = 'DI0000000000000000000000000002';

INSERT IGNORE INTO order_item (id, order_id, dish_id, dish_name, price, quantity)
SELECT MD5(CONCAT('seed-item-2-', d.id)), 'SD0000000000000000000000000001',
       d.id, d.dish_name, d.price, 1
FROM dish d WHERE d.id = 'DI0000000000000000000000000001';

INSERT IGNORE INTO order_item (id, order_id, dish_id, dish_name, price, quantity)
SELECT MD5(CONCAT('seed-item-3-', d.id)), 'SD0000000000000000000000000002',
       d.id, d.dish_name, d.price, 1
FROM dish d WHERE d.id = 'DI0000000000000000000000000005';

INSERT IGNORE INTO order_item (id, order_id, dish_id, dish_name, price, quantity)
SELECT MD5(CONCAT('seed-item-4-', d.id)), 'SD0000000000000000000000000002',
       d.id, d.dish_name, d.price, 1
FROM dish d WHERE d.id = 'DI0000000000000000000000000004';

INSERT IGNORE INTO order_item (id, order_id, dish_id, dish_name, price, quantity)
SELECT MD5(CONCAT('seed-item-5-', d.id)), 'SD0000000000000000000000000003',
       d.id, d.dish_name, d.price, 1
FROM dish d WHERE d.id = 'DI0000000000000000000000000002';

INSERT IGNORE INTO order_item (id, order_id, dish_id, dish_name, price, quantity)
SELECT MD5(CONCAT('seed-item-6-', d.id)), 'SD0000000000000000000000000003',
       d.id, d.dish_name, d.price, 2
FROM dish d WHERE d.id = 'DI0000000000000000000000000007';

INSERT IGNORE INTO order_item (id, order_id, dish_id, dish_name, price, quantity)
SELECT MD5(CONCAT('seed-item-7-', d.id)), 'SD0000000000000000000000000004',
       d.id, d.dish_name, d.price, 1
FROM dish d WHERE d.id = 'DI0000000000000000000000000001';

INSERT IGNORE INTO order_item (id, order_id, dish_id, dish_name, price, quantity)
SELECT MD5(CONCAT('seed-item-8-', d.id)), 'SD0000000000000000000000000004',
       d.id, d.dish_name, d.price, 1
FROM dish d WHERE d.id = 'DI0000000000000000000000000004';

-- 订单状态流转记录（学生订单详情的时间轴依赖它）
INSERT IGNORE INTO order_status_log (id, order_id, from_status, to_status, operator_id, operator_role, reason, create_time)
VALUES
('SL0000000000000000000000000001', 'SD0000000000000000000000000001', 0, 0, 'U000000000000000000000000000001', 'STUDENT', '学生下单', '2026-12-17 12:01:00'),
('SL0000000000000000000000000002', 'SD0000000000000000000000000002', 0, 1, 'U000000000000000000000000000002', 'MERCHANT', '商家接单', '2026-12-17 12:02:30'),
('SL0000000000000000000000000003', 'SD0000000000000000000000000003', 1, 2, 'U000000000000000000000000000002', 'MERCHANT', '商家出餐', '2026-12-17 12:08:00'),
('SL0000000000000000000000000004', 'SD0000000000000000000000000004', 1, 2, 'U000000000000000000000000000002', 'MERCHANT', '商家出餐', '2026-12-17 12:09:00');

DROP TEMPORARY TABLE IF EXISTS seed_review_map;

-- ---------------------------------------------------------------------
-- 6) 首页「热门菜品」榜（Redis，非 SQL）
--    Flink 作业未运行时 cache:dish:hot:flink 为空，首页热门板块会隐藏。
--    演示前预热一次即可（24 小时过期，够答辩用）：
--    redis-cli zadd cache:dish:hot:flink 186 DI000000000000000000000000000018 154 DI000000000000000000000000000033 132 DI000000000000000000000000000011 118 DI000000000000000000000000000010 97 DI000000000000000000000000000004 84 DI000000000000000000000000000026 76 DI000000000000000000000000000024 61 DI000000000000000000000000000023
--    redis-cli expire cache:dish:hot:flink 86400
--    另：user_behavior 的 VIEW 行（/behavior/hot 对照口径）可用
--    POST /api/behavior {"dishId":"..","shopId":"..","action":"VIEW"} 灌入。
-- ---------------------------------------------------------------------