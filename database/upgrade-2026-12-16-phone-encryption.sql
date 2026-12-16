-- 数据库敏感字段扩展加密：sys_user.phone、merchant.contact_phone、shop.phone（2026-12-16）
USE campus_ai_delivery;

ALTER TABLE sys_user MODIFY phone VARCHAR(255) DEFAULT NULL;
ALTER TABLE merchant MODIFY contact_phone VARCHAR(255) DEFAULT NULL;
ALTER TABLE shop MODIFY phone VARCHAR(255) DEFAULT NULL;
