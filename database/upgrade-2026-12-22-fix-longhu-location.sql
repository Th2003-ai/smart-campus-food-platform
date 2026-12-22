-- 修正餐厅地图坐标（2026-12-22）
-- 龙湖餐厅：原坐标落在西苑麦当劳/品悦驿站附近，改为 OpenStreetMap「川师龙湖餐厅、云海餐厅」点位换算的 GCJ-02。
-- 秋实美食城：定位到第三学生食堂（第三食堂二层）。
USE campus_ai_delivery;

UPDATE shop
SET lat = 30.566984,
    lng = 104.198070
WHERE id = 'SH0000000000000000000000000001';

UPDATE shop
SET lat = 30.562525,
    lng = 104.204721
WHERE id = 'SH0000000000000000000000000003';
