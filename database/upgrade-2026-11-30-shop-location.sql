-- =====================================================================
-- 店铺坐标（骑手地图用），坐标采用高德 GCJ-02
-- 中心点：四川师范大学狮子山校区（成都锦江区）
-- 可重复执行
-- =====================================================================
USE campus_ai_delivery;

ALTER TABLE shop
    ADD COLUMN lat DECIMAL(10,6) DEFAULT NULL COMMENT '纬度（GCJ-02）',
    ADD COLUMN lng DECIMAL(10,6) DEFAULT NULL COMMENT '经度（GCJ-02）';

UPDATE shop SET lat = 30.566875, lng = 104.198575 WHERE id = 'SH0000000000000000000000000001';
UPDATE shop SET lat = 30.562877, lng = 104.204167 WHERE id = 'SH0000000000000000000000000002';
UPDATE shop SET lat = 30.562625, lng = 104.205025 WHERE id = 'SH0000000000000000000000000003';
