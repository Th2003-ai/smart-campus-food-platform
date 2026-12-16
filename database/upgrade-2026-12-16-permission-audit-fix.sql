-- 权限审计补漏（2026-12-16）：补齐未授权接口，清理旧接口权限
USE campus_ai_delivery;

DELETE FROM sys_group_priv WHERE module='chat' AND method='requestService';
DELETE FROM sys_group_priv WHERE module='ai' AND method='chatStream';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT','ai','chatStream'),
  ('GMERCHANT','ai','chatStream'),
  ('GRIDER','ai','chatStream'),
  ('GADMIN','ai','chatStream');
DELETE FROM sys_group_priv WHERE module='auth' AND method='switchRole';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT','auth','switchRole'),
  ('GMERCHANT','auth','switchRole'),
  ('GRIDER','auth','switchRole'),
  ('GADMIN','auth','switchRole');
DELETE FROM sys_group_priv WHERE module='chat' AND method='rate';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT','chat','rate'),
  ('GMERCHANT','chat','rate'),
  ('GRIDER','chat','rate'),
  ('GADMIN','chat','rate');
DELETE FROM sys_group_priv WHERE module='chat' AND method='recall';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT','chat','recall'),
  ('GMERCHANT','chat','recall'),
  ('GRIDER','chat','recall'),
  ('GADMIN','chat','recall');
DELETE FROM sys_group_priv WHERE module='chat' AND method='requestSupport';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT','chat','requestSupport'),
  ('GMERCHANT','chat','requestSupport'),
  ('GRIDER','chat','requestSupport'),
  ('GADMIN','chat','requestSupport');
DELETE FROM sys_group_priv WHERE module='chat' AND method='intervene';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','chat','intervene');
DELETE FROM sys_group_priv WHERE module='chat' AND method='orderRooms';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','chat','orderRooms');
DELETE FROM sys_group_priv WHERE module='chat' AND method='supportRooms';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','chat','supportRooms');
DELETE FROM sys_group_priv WHERE module='chat' AND method='transfer';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','chat','transfer');
DELETE FROM sys_group_priv WHERE module='dish' AND method='searchAfter';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT','dish','searchAfter'),
  ('GMERCHANT','dish','searchAfter'),
  ('GRIDER','dish','searchAfter'),
  ('GADMIN','dish','searchAfter');
DELETE FROM sys_group_priv WHERE module='rider' AND method='location';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GRIDER','rider','location');
DELETE FROM sys_group_priv WHERE module='admines' AND method='status';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','admines','status');
DELETE FROM sys_group_priv WHERE module='admines' AND method='sync';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','admines','sync');
DELETE FROM sys_group_priv WHERE module='admingroup' AND method='create';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','admingroup','create');
DELETE FROM sys_group_priv WHERE module='admingroup' AND method='delete';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','admingroup','delete');
DELETE FROM sys_group_priv WHERE module='admingroup' AND method='endpoints';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','admingroup','endpoints');
DELETE FROM sys_group_priv WHERE module='admingroup' AND method='matrix';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','admingroup','matrix');
DELETE FROM sys_group_priv WHERE module='admingroup' AND method='savePrivs';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','admingroup','savePrivs');
DELETE FROM sys_group_priv WHERE module='admingroup' AND method='setUserGroups';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','admingroup','setUserGroups');
DELETE FROM sys_group_priv WHERE module='admingroup' AND method='users';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','admingroup','users');
DELETE FROM sys_group_priv WHERE module='adminlog' AND method='clean';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','adminlog','clean');
DELETE FROM sys_group_priv WHERE module='adminlog' AND method='detail';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','adminlog','detail');
DELETE FROM sys_group_priv WHERE module='adminlog' AND method='modules';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','adminlog','modules');
DELETE FROM sys_group_priv WHERE module='adminlog' AND method='page';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','adminlog','page');
DELETE FROM sys_group_priv WHERE module='adminmonitor' AND method='overview';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','adminmonitor','overview');
DELETE FROM sys_group_priv WHERE module='adminpermission' AND method='saveUserPerms';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','adminpermission','saveUserPerms');
DELETE FROM sys_group_priv WHERE module='adminpermission' AND method='updateUserRoles';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','adminpermission','updateUserRoles');
DELETE FROM sys_group_priv WHERE module='adminpermission' AND method='userPerms';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN','adminpermission','userPerms');
