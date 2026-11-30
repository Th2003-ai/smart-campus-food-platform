-- =====================================================================
-- 个人权限（用户级覆盖）——仿禅道「角色权限 + 个人权限」两层模型
--
-- 生效规则（DENY 优先）：
--   最终权限 = 角色权限 + 个人 ALLOW - 个人 DENY
--
-- effect：ALLOW 额外授权；DENY 单独禁用（即使角色有，也禁用）
-- 只影响该用户，不影响同角色的其他用户。
-- 可重复执行。
-- =====================================================================
USE campus_ai_delivery;

CREATE TABLE IF NOT EXISTS sys_user_permission (
    id          VARCHAR(32) NOT NULL COMMENT '主键',
    user_id     VARCHAR(32) NOT NULL COMMENT '用户ID（sys_user.id）',
    permission  VARCHAR(64) NOT NULL COMMENT '权限码',
    effect      VARCHAR(8)  NOT NULL DEFAULT 'ALLOW' COMMENT 'ALLOW 额外授权 / DENY 单独禁用',
    create_time DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_perm (user_id, permission),
    KEY idx_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='用户个人权限覆盖表';

-- 客服会话房间ID形如 SUPPORT:{32位用户ID}（40 字符），原 VARCHAR(32) 放不下
ALTER TABLE chat_message MODIFY COLUMN order_id VARCHAR(64) NOT NULL COMMENT '会话ID：订单ID，或客服 SUPPORT:{userId}';
