-- 聊天链路权限补齐：撤回 / 满意度评价 / 转接 三类接口原来没给用户组授权，
-- 由于 AuthInterceptor 是「默认拒绝」，非管理员调用一律 403。
-- 用法：mysql -uroot -p campus_ai_delivery < upgrade-2026-12-17-chat-priv-fix.sql
-- 权限项 = 模块.方法，模块取控制器类名去掉 Controller（chat），方法取 Java 方法名。

-- 撤回消息：学生 / 商户 / 骑手都能撤回自己 2 分钟内的消息
-- 注意：sys_group_priv.group_id 存的是 sys_group.id（GSTUDENT/GMERCHANT/GRIDER/GADMIN），不是 code（STUDENT…）
INSERT INTO sys_group_priv (group_id, module, method, data_scope)
SELECT g.id, 'chat', 'recall', 'ALL'
FROM sys_group g
WHERE g.id IN ('GSTUDENT', 'GMERCHANT', 'GRIDER')
  AND NOT EXISTS (
    SELECT 1 FROM sys_group_priv p WHERE p.group_id = g.id AND p.module = 'chat' AND p.method = 'recall'
  );

-- 满意度评价：三端用户都能评价结束的客服会话
INSERT INTO sys_group_priv (group_id, module, method, data_scope)
SELECT g.id, 'chat', 'rate', 'ALL'
FROM sys_group g
WHERE g.id IN ('GSTUDENT', 'GMERCHANT', 'GRIDER')
  AND NOT EXISTS (
    SELECT 1 FROM sys_group_priv p WHERE p.group_id = g.id AND p.module = 'chat' AND p.method = 'rate'
  );

-- 转接客服会话：仅管理员
INSERT INTO sys_group_priv (group_id, module, method, data_scope)
SELECT g.id, 'chat', 'transfer', 'ALL'
FROM sys_group g
WHERE g.id = 'GADMIN'
  AND NOT EXISTS (
    SELECT 1 FROM sys_group_priv p WHERE p.group_id = g.id AND p.module = 'chat' AND p.method = 'transfer'
  );
