-- =====================================================================
-- 收货地址敏感字段加密（AES-GCM）
-- receiver / phone / detail 改为密文存储，长度放宽；存量明文由启动迁移自动加密
-- 可重复执行（幂等）
-- =====================================================================
USE campus_ai_delivery;

ALTER TABLE user_address
    MODIFY receiver VARCHAR(255) NOT NULL,
    MODIFY phone    VARCHAR(255) NOT NULL,
    MODIFY detail   VARCHAR(500) DEFAULT NULL;
