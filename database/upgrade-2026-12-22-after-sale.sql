-- 售后闭环：学生申请 → 商家处理 → 平台仲裁 → 退款（2026-12-22）
USE campus_ai_delivery;

CREATE TABLE IF NOT EXISTS after_sale (
    id              VARCHAR(32)  NOT NULL,
    after_sale_no   VARCHAR(32)  NOT NULL,
    order_id        VARCHAR(32)  NOT NULL,
    order_no        VARCHAR(64)           DEFAULT NULL,
    user_id         VARCHAR(32)  NOT NULL,
    merchant_id     VARCHAR(32)  NOT NULL,
    type            VARCHAR(16)  NOT NULL DEFAULT 'REFUND',
    reason          VARCHAR(200) NOT NULL,
    description     VARCHAR(500)          DEFAULT NULL,
    evidence        TEXT                  DEFAULT NULL,
    apply_amount    DECIMAL(10,2) NOT NULL DEFAULT 0,
    approved_amount DECIMAL(10,2)         DEFAULT NULL,
    status          TINYINT      NOT NULL DEFAULT 0,
    merchant_reply  VARCHAR(500)          DEFAULT NULL,
    platform_reply  VARCHAR(500)          DEFAULT NULL,
    handler_id      VARCHAR(32)           DEFAULT NULL,
    create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    finish_time     DATETIME              DEFAULT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_after_sale_no (after_sale_no),
    KEY idx_after_sale_order (order_id),
    KEY idx_after_sale_user (user_id),
    KEY idx_after_sale_merchant (merchant_id),
    KEY idx_after_sale_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='售后申请单';

-- 三端菜单
DELETE FROM sys_menu WHERE id IN ('M10012', 'M20009', 'M40017');
INSERT INTO sys_menu (id, parent_id, menu_name, menu_type, path, icon, sort, visible, status) VALUES
('M10012', '100', '售后服务', 1, '/student/after-sales', 'Service', 120, 1, 1),
('M20009', '200', '售后管理', 1, '/merchant/after-sales', 'Refresh', 90, 1, 1),
('M40017', '400', '售后仲裁', 1, '/admin/after-sales', 'Tickets', 170, 1, 1);

-- 权限
DELETE FROM sys_group_priv WHERE (module = 'aftersale' AND method IN ('apply','list','cancel'))
  OR (module = 'merchantaftersale' AND method IN ('list','approve','reject'))
  OR (module = 'adminaftersale' AND method IN ('list','arbitrate'));
INSERT INTO sys_group_priv (group_id, module, method) VALUES
('GSTUDENT', 'aftersale', 'apply'),
('GSTUDENT', 'aftersale', 'list'),
('GSTUDENT', 'aftersale', 'cancel'),
('GMERCHANT', 'merchantaftersale', 'list'),
('GMERCHANT', 'merchantaftersale', 'approve'),
('GMERCHANT', 'merchantaftersale', 'reject'),
('GADMIN', 'adminaftersale', 'list'),
('GADMIN', 'adminaftersale', 'arbitrate');
