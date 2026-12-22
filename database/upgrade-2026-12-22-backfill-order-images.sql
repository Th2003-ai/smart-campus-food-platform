-- 补齐历史订单明细的菜品图片快照（2026-12-22）
-- 旧订单下单时 dish.image 为空或未保存，导致订单页只能显示占位图。
USE campus_ai_delivery;

UPDATE order_item oi
JOIN dish d ON d.id = oi.dish_id
SET oi.dish_image = d.image
WHERE (oi.dish_image IS NULL OR oi.dish_image = '')
  AND d.image IS NOT NULL
  AND d.image <> '';
