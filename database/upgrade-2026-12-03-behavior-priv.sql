-- 2026-12-03 行为采集 + 操作日志需要的权限行（禅道式 module.method）
-- 说明：ADMIN 组在 AuthInterceptor 里直接绕过；其余组按需授予。
INSERT IGNORE INTO sys_group_priv (group_id, module, method, data_scope) VALUES
  ('GSTUDENT',  'behavior', 'record',  'SELF'),
  ('GSTUDENT',  'behavior', 'hot',     'ALL'),
  ('GSTUDENT',  'behavior', 'mine',    'SELF'),
  ('GMERCHANT', 'behavior', 'hot',     'ALL'),
  ('GRIDER',    'behavior', 'hot',     'ALL'),
  ('GSTUDENT',  'chat',     'unread',  'SELF'),
  ('GMERCHANT', 'chat',     'unread',  'SELF'),
  ('GRIDER',    'chat',     'unread',  'SELF');
