-- =====================================================================
-- 订单群聊：客服介入
--   一个订单 = 一个群聊（顾客 / 商家 / 骑手 / 客服同群），
--   顾客、商家、骑手都可以「申请客服介入」，客服在工作台点开即介入。
--
--   复用 chat_session（room_id 主键，assignee_id = 介入客服，status 0 进行中 / 1 已结案）：
--     - 申请介入：插/更新一行 status=0、assignee_id 为空 → 工作台显示「待介入」
--     - 客服介入：assignee_id = 管理员，status 保持 0 → 显示客服昵称
--   因此本脚本不改表结构，只补接口权限。
-- =====================================================================

-- 申请客服介入（顾客 / 商家 / 骑手）
INSERT IGNORE INTO sys_group_priv (group_id, module, method, data_scope) VALUES
  ('GSTUDENT',  'chat', 'requestSupport', 'ALL'),
  ('GMERCHANT', 'chat', 'requestSupport', 'ALL'),
  ('GRIDER',    'chat', 'requestSupport', 'ALL');

-- 客服介入订单群聊（管理端）
INSERT IGNORE INTO sys_group_priv (group_id, module, method, data_scope) VALUES
  ('GADMIN', 'chat', 'intervene', 'ALL');

-- 校验：应当各有 1 行
-- SELECT group_id, module, method FROM sys_group_priv
--  WHERE module = 'chat' AND method IN ('requestSupport', 'intervene');
