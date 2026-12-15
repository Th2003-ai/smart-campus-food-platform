-- 缇よ亰锛氱兢 + 鎴愬憳 + 鏉冮檺锛?026-12-15锛?-- 鎴块棿 ID 绾﹀畾锛欸RP:{chat_group.id}锛涙秷鎭粛钀?chat_message锛坥rder_id 瀛樻埧闂?ID锛?
USE campus_ai_delivery;

CREATE TABLE IF NOT EXISTS chat_group (
  id          varchar(32)  NOT NULL COMMENT '缇D',
  name        varchar(64)  NOT NULL COMMENT '缇ゅ悕',
  owner_id    varchar(32)  NOT NULL COMMENT '缇や富 sys_user.id',
  create_time datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_group_owner (owner_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '缇よ亰';

CREATE TABLE IF NOT EXISTS chat_group_member (
  id        varchar(32)  NOT NULL COMMENT '涓婚敭',
  group_id  varchar(32)  NOT NULL COMMENT '缇D',
  user_id   varchar(32)  NOT NULL COMMENT '鎴愬憳 sys_user.id',
  role      varchar(16)  NOT NULL DEFAULT '' COMMENT '鍏ョ兢鏃剁殑瑙掕壊',
  join_time datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_group_user (group_id, user_id),
  KEY idx_member_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '缇ゆ垚鍛?;

-- 鏉冮檺锛氭ā鍧?chat锛屾柟娉曞悕涓?ChatController 鏂规硶涓€鑷达紙AuthInterceptor 鎸?module.method 鏍￠獙锛?DELETE FROM sys_group_priv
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
