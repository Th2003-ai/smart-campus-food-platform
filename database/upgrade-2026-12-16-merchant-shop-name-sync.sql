-- 演示数据：商户名、店铺名、登录昵称统一（2026-12-16）
USE campus_ai_delivery;

UPDATE merchant SET merchant_name='龙湖餐厅' WHERE id='M000000000000000000000000000001';
UPDATE merchant SET merchant_name='浣水餐厅' WHERE id='M000000000000000000000000000002';
UPDATE merchant SET merchant_name='秋实美食城' WHERE id='M000000000000000000000000000003';

UPDATE shop SET shop_name='龙湖餐厅', description='校园食堂·龙湖，家常菜与教工窗口' WHERE id='SH0000000000000000000000000001';
UPDATE shop SET shop_name='浣水餐厅' WHERE id='SH0000000000000000000000000002';
UPDATE shop SET shop_name='秋实美食城', description='校园食堂·秋实，窗口多、性价比高' WHERE id='SH0000000000000000000000000003';

UPDATE sys_user SET nickname='龙湖餐厅' WHERE id='U000000000000000000000000000002';
UPDATE sys_user SET nickname='浣水餐厅' WHERE id='U000000000000000000000000000005';
UPDATE sys_user SET nickname='秋实美食城' WHERE id='U000000000000000000000000000006';
