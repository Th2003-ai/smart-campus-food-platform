-- 2026-12-09 实时热度榜接口开放（module.method 与 Java 方法名一致：BehaviorController#flinkHot）
INSERT IGNORE INTO sys_group_priv (group_id, module, method, data_scope) VALUES
  ('GSTUDENT',  'behavior', 'flinkHot', 'ALL'),
  ('GMERCHANT', 'behavior', 'flinkHot', 'ALL'),
  ('GRIDER',    'behavior', 'flinkHot', 'ALL');
