-- 配送轨迹接口权限：模块名按 DeliveryTrackController 去 Controller 后小写 = deliverytrack
-- 方法名 track；服务内部会再校验订单参与者身份，所以这里给四个角色组放行即可
USE campus_ai_delivery;

DELETE FROM sys_group_priv
 WHERE module = 'deliverytrack' AND method = 'track';

INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT', 'deliverytrack', 'track'),
  ('GMERCHANT', 'deliverytrack', 'track'),
  ('GRIDER', 'deliverytrack', 'track'),
  ('GADMIN', 'deliverytrack', 'track');
