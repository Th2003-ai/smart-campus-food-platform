-- 群聊：群 + 成员 + 权限（2026-12-15）
-- 房间 ID 约定：GRP:{chat_group.id}；消息仍落 chat_message（order_id 存房间 ID）
USE campus_ai_delivery;

CREATE TABLE IF NOT EXISTS chat_group (
  id          varchar(32)  NOT NULL COMMENT '群ID',
  name        varchar(64)  NOT NULL COMMENT '群名',
  owner_id    varchar(32)  NOT NULL COMMENT '群主 sys_user.id',
  create_time datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_group_owner (owner_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '群聊';

CREATE TABLE IF NOT EXISTS chat_group_member (
  id        varchar(32)  NOT NULL COMMENT '主键',
  group_id  varchar(32)  NOT NULL COMMENT '群ID',
  user_id   varchar(32)  NOT NULL COMMENT '成员 sys_user.id',
  `role`    varchar(16)  NOT NULL DEFAULT '' COMMENT '进群时的角色',
  join_time datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_group_user (group_id, user_id),
  KEY idx_member_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '群成员';

-- 权限：模块 chat，方法名与 ChatController 方法一致（AuthInterceptor 按 module.method 校验）
DELETE FROM sys_group_priv
 WHERE module = 'chat'
   AND method IN ('createGroup', 'myGroups', 'groupCandidates', 'groupDetail',
                  'addGroupMembers', 'leaveGroup', 'supportRoom', 'read');

INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT', 'chat', 'createGroup'),
  ('GSTUDENT', 'chat', 'myGroups'),
  ('GSTUDENT', 'chat', 'groupCandidates'),
  ('GSTUDENT', 'chat', 'groupDetail'),
  ('GSTUDENT', 'chat', 'addGroupMembers'),
  ('GSTUDENT', 'chat', 'leaveGroup'),
  ('GSTUDENT', 'chat', 'supportRoom'),
  ('GMERCHANT', 'chat', 'createGroup'),
  ('GMERCHANT', 'chat', 'myGroups'),
  ('GMERCHANT', 'chat', 'groupCandidates'),
  ('GMERCHANT', 'chat', 'groupDetail'),
  ('GMERCHANT', 'chat', 'addGroupMembers'),
  ('GMERCHANT', 'chat', 'leaveGroup'),
  ('GMERCHANT', 'chat', 'supportRoom'),
  ('GRIDER', 'chat', 'createGroup'),
  ('GRIDER', 'chat', 'myGroups'),
  ('GRIDER', 'chat', 'groupCandidates'),
  ('GRIDER', 'chat', 'groupDetail'),
  ('GRIDER', 'chat', 'addGroupMembers'),
  ('GRIDER', 'chat', 'leaveGroup'),
  ('GRIDER', 'chat', 'supportRoom'),
  ('GADMIN', 'chat', 'createGroup'),
  ('GADMIN', 'chat', 'myGroups'),
  ('GADMIN', 'chat', 'groupCandidates'),
  ('GADMIN', 'chat', 'groupDetail'),
  ('GADMIN', 'chat', 'addGroupMembers'),
  ('GADMIN', 'chat', 'leaveGroup'),
  ('GADMIN', 'chat', 'supportRoom');

-- 已读接口（AuthInterceptor 按 module.method 校验，方法名 read）
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT', 'chat', 'read'),
  ('GMERCHANT', 'chat', 'read'),
  ('GRIDER', 'chat', 'read'),
  ('GADMIN', 'chat', 'read');
