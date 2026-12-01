-- =====================================================================
-- RBAC：用户—角色 多对多
--
-- 原模型：sys_user.role 一个字段只能挂一个角色。
-- 新模型：sys_user_role 关联表，一个用户可以拥有多个角色；
--         角色再通过 sys_role_permission 拥有权限。
--         sys_user.role 保留为「主角色」，用于决定登录进入哪个端。
-- 可重复执行。
-- =====================================================================
USE campus_ai_delivery;

CREATE TABLE IF NOT EXISTS sys_user_role (
    id          VARCHAR(32) NOT NULL COMMENT '主键',
    user_id     VARCHAR(32) NOT NULL COMMENT '用户ID（sys_user.id）',
    role_code   VARCHAR(32) NOT NULL COMMENT '角色编码（sys_role.code）',
    primary_flag TINYINT    NOT NULL DEFAULT 0 COMMENT '是否主角色：1是（决定登录端）',
    create_time DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_role (user_id, role_code),
    KEY idx_user (user_id),
    KEY idx_role (role_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='用户角色关联表（多对多）';

-- 把现有 sys_user.role 迁移成关联表里的主角色
INSERT IGNORE INTO sys_user_role (id, user_id, role_code, primary_flag)
SELECT CONCAT('UR', REPLACE(UUID(), '-', '')), u.id, u.role, 1
FROM sys_user u
WHERE u.role IS NOT NULL AND u.role <> '';
