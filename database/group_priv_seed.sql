-- 用户组权限（禅道式：模块-方法粒度）初始化数据
-- 由 docs/gen_group_priv.py 扫描 Controller 生成，勿手改
USE campus_ai_delivery;

CREATE TABLE IF NOT EXISTS sys_group (
  id          VARCHAR(32)  NOT NULL COMMENT '用户组ID',
  code        VARCHAR(32)  NOT NULL COMMENT '组编码',
  name        VARCHAR(64)  NOT NULL COMMENT '组名称',
  builtin     TINYINT      NOT NULL DEFAULT 0 COMMENT '1=内置组',
  remark      VARCHAR(255)          DEFAULT NULL,
  create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id), UNIQUE KEY uk_group_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户组（一人可属多组，权限取并集）';

CREATE TABLE IF NOT EXISTS sys_group_user (
  id       BIGINT      NOT NULL AUTO_INCREMENT,
  group_id VARCHAR(32) NOT NULL,
  user_id  VARCHAR(32) NOT NULL,
  PRIMARY KEY (id), UNIQUE KEY uk_group_user (group_id, user_id), KEY idx_gu_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户-用户组';

CREATE TABLE IF NOT EXISTS sys_group_priv (
  id         BIGINT      NOT NULL AUTO_INCREMENT,
  group_id   VARCHAR(32) NOT NULL COMMENT '用户组ID',
  module     VARCHAR(64) NOT NULL COMMENT '模块=控制器名，例如 dish',
  method     VARCHAR(64) NOT NULL COMMENT '方法=接口名，例如 create',
  data_scope VARCHAR(16) NOT NULL DEFAULT 'ALL' COMMENT 'ALL/SHOP/SELF',
  PRIMARY KEY (id), UNIQUE KEY uk_group_priv (group_id, module, method)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户组权限（模块-方法粒度，默认拒绝）';

INSERT IGNORE INTO sys_group (id, code, name, builtin) VALUES
  ('GSTUDENT', 'STUDENT', '学生组', 1),
  ('GMERCHANT', 'MERCHANT', '商户组', 1),
  ('GRIDER', 'RIDER', '骑手组', 1),
  ('GADMIN', 'ADMIN', '管理员组', 1);

-- 按现有 sys_user.role 建立成员关系（一人一组，后续可在页面上加多组）
INSERT IGNORE INTO sys_group_user (group_id, user_id) SELECT 'GSTUDENT', id FROM sys_user WHERE role = 'STUDENT';
INSERT IGNORE INTO sys_group_user (group_id, user_id) SELECT 'GMERCHANT', id FROM sys_user WHERE role = 'MERCHANT';
INSERT IGNORE INTO sys_group_user (group_id, user_id) SELECT 'GRIDER', id FROM sys_user WHERE role = 'RIDER';
INSERT IGNORE INTO sys_group_user (group_id, user_id) SELECT 'GADMIN', id FROM sys_user WHERE role = 'ADMIN';

-- 权限行：230 条（127 个接口）
INSERT IGNORE INTO sys_group_priv (group_id, module, method) VALUES
  ('GADMIN', 'adminaudit', 'listMerchants'),
  ('GADMIN', 'adminaudit', 'listRiders'),
  ('GADMIN', 'adminaudit', 'listShops'),
  ('GADMIN', 'adminaudit', 'auditMerchant'),
  ('GADMIN', 'adminaudit', 'auditRider'),
  ('GADMIN', 'adminaudit', 'banShop'),
  ('GADMIN', 'adminaudit', 'banRider'),
  ('GADMIN', 'adminconfig', 'list'),
  ('GADMIN', 'adminconfig', 'save'),
  ('GADMIN', 'admindashboard', 'overview'),
  ('GADMIN', 'admindashboard', 'trend'),
  ('GADMIN', 'admindashboard', 'shopRanking'),
  ('GADMIN', 'admindashboard', 'dishRanking'),
  ('GADMIN', 'admindashboard', 'categoryShare'),
  ('GADMIN', 'admindashboard', 'hourDistribution'),
  ('GADMIN', 'admindashboard', 'tagCloud'),
  ('GADMIN', 'adminknowledge', 'list'),
  ('GADMIN', 'adminknowledge', 'save'),
  ('GADMIN', 'adminknowledge', 'remove'),
  ('GADMIN', 'adminorderops', 'sweepTimeout'),
  ('GADMIN', 'adminpermission', 'matrix'),
  ('GADMIN', 'adminpermission', 'saveRole'),
  ('GADMIN', 'adminpermission', 'users'),
  ('GADMIN', 'adminpermission', 'createUser'),
  ('GADMIN', 'adminpermission', 'updateUserRole'),
  ('GADMIN', 'adminpermission', 'updateUserStatus'),
  ('GADMIN', 'adminpermission', 'resetPassword'),
  ('GADMIN', 'adminpermission', 'deleteUser'),
  ('GADMIN', 'adminrole', 'list'),
  ('GADMIN', 'adminrole', 'create'),
  ('GADMIN', 'adminrole', 'update'),
  ('GADMIN', 'adminrole', 'delete'),
  ('GADMIN', 'adminticket', 'list'),
  ('GSTUDENT', 'adminticket', 'mine'),
  ('GMERCHANT', 'adminticket', 'mine'),
  ('GRIDER', 'adminticket', 'mine'),
  ('GADMIN', 'adminticket', 'mine'),
  ('GADMIN', 'adminticket', 'handle'),
  ('GADMIN', 'menu', 'tree'),
  ('GADMIN', 'menu', 'list'),
  ('GSTUDENT', 'ai', 'aiOrder'),
  ('GSTUDENT', 'ai', 'semanticSearch'),
  ('GMERCHANT', 'ai', 'semanticSearch'),
  ('GRIDER', 'ai', 'semanticSearch'),
  ('GADMIN', 'ai', 'semanticSearch'),
  ('GSTUDENT', 'ai', 'recommend'),
  ('GSTUDENT', 'ai', 'dietReport'),
  ('GSTUDENT', 'ai', 'chat'),
  ('GMERCHANT', 'ai', 'chat'),
  ('GRIDER', 'ai', 'chat'),
  ('GADMIN', 'ai', 'chat'),
  ('GSTUDENT', 'ai', 'clearChat'),
  ('GMERCHANT', 'ai', 'clearChat'),
  ('GRIDER', 'ai', 'clearChat'),
  ('GADMIN', 'ai', 'clearChat'),
  ('GSTUDENT', 'ai', 'aiOrderStream'),
  ('GSTUDENT', 'chat', 'unread'),
  ('GMERCHANT', 'chat', 'unread'),
  ('GRIDER', 'chat', 'unread'),
  ('GADMIN', 'chat', 'unread'),
  ('GSTUDENT', 'behavior', 'record'),
  ('GSTUDENT', 'behavior', 'hot'),
  ('GSTUDENT', 'behavior', 'flinkHot'),
  ('GSTUDENT', 'behavior', 'mine'),
  ('GMERCHANT', 'merchantai', 'analyzeReview'),
  ('GMERCHANT', 'merchantai', 'reviewReport'),
  ('GMERCHANT', 'merchantai', 'businessReport'),
  ('GADMIN', 'cacheops', 'switchNullCache'),
  ('GADMIN', 'cacheops', 'hotKeys'),
  ('GADMIN', 'cacheops', 'resetHotKeys'),
  ('GADMIN', 'cacheops', 'refreshDicts'),
  ('GADMIN', 'cacheops', 'compare'),
  ('GADMIN', 'cacheops', 'status'),
  ('GSTUDENT', 'dict', 'snapshot'),
  ('GMERCHANT', 'dict', 'snapshot'),
  ('GRIDER', 'dict', 'snapshot'),
  ('GADMIN', 'dict', 'snapshot'),
  ('GSTUDENT', 'dict', 'detail'),
  ('GMERCHANT', 'dict', 'detail'),
  ('GRIDER', 'dict', 'detail'),
  ('GADMIN', 'dict', 'detail'),
  ('GSTUDENT', 'cart', 'list'),
  ('GSTUDENT', 'cart', 'add'),
  ('GSTUDENT', 'cart', 'updateQuantity'),
  ('GSTUDENT', 'cart', 'updateSelected'),
  ('GSTUDENT', 'cart', 'remove'),
  ('GSTUDENT', 'cart', 'clear'),
  ('GSTUDENT', 'chat', 'history'),
  ('GMERCHANT', 'chat', 'history'),
  ('GRIDER', 'chat', 'history'),
  ('GADMIN', 'chat', 'history'),
  ('GSTUDENT', 'chat', 'send'),
  ('GMERCHANT', 'chat', 'send'),
  ('GRIDER', 'chat', 'send'),
  ('GADMIN', 'chat', 'send'),
  ('GSTUDENT', 'chat', 'requestService'),
  ('GMERCHANT', 'chat', 'requestService'),
  ('GRIDER', 'chat', 'requestService'),
  ('GADMIN', 'chat', 'requestService'),
  ('GRIDER', 'rider', 'hall'),
  ('GRIDER', 'rider', 'grab'),
  ('GRIDER', 'rider', 'pickup'),
  ('GRIDER', 'rider', 'deliver'),
  ('GRIDER', 'rider', 'myOrders'),
  ('GRIDER', 'rider', 'income'),
  ('GRIDER', 'rider', 'updateWorkStatus'),
  ('GRIDER', 'rider', 'profile'),
  ('GRIDER', 'rider', 'heartbeat'),
  ('GSTUDENT', 'dish', 'detail'),
  ('GMERCHANT', 'dish', 'detail'),
  ('GRIDER', 'dish', 'detail'),
  ('GADMIN', 'dish', 'detail'),
  ('GSTUDENT', 'dish', 'search'),
  ('GMERCHANT', 'dish', 'search'),
  ('GRIDER', 'dish', 'search'),
  ('GADMIN', 'dish', 'search'),
  ('GSTUDENT', 'dish', 'cover'),
  ('GMERCHANT', 'dish', 'cover'),
  ('GRIDER', 'dish', 'cover'),
  ('GADMIN', 'dish', 'cover'),
  ('GMERCHANT', 'merchantdish', 'list'),
  ('GMERCHANT', 'merchantdish', 'save'),
  ('GMERCHANT', 'merchantdish', 'updateStatus'),
  ('GMERCHANT', 'merchantdish', 'updateStock'),
  ('GMERCHANT', 'merchantdish', 'categories'),
  ('GMERCHANT', 'merchantdish', 'topDishes'),
  ('GMERCHANT', 'merchantdish', 'batchStatus'),
  ('GMERCHANT', 'merchantdish', 'remove'),
  ('GSTUDENT', 'file', 'init'),
  ('GMERCHANT', 'file', 'init'),
  ('GRIDER', 'file', 'init'),
  ('GADMIN', 'file', 'init'),
  ('GSTUDENT', 'file', 'uploadChunk'),
  ('GMERCHANT', 'file', 'uploadChunk'),
  ('GRIDER', 'file', 'uploadChunk'),
  ('GADMIN', 'file', 'uploadChunk'),
  ('GSTUDENT', 'file', 'complete'),
  ('GMERCHANT', 'file', 'complete'),
  ('GRIDER', 'file', 'complete'),
  ('GADMIN', 'file', 'complete'),
  ('GSTUDENT', 'file', 'batch'),
  ('GMERCHANT', 'file', 'batch'),
  ('GRIDER', 'file', 'batch'),
  ('GADMIN', 'file', 'batch'),
  ('GSTUDENT', 'file', 'list'),
  ('GMERCHANT', 'file', 'list'),
  ('GRIDER', 'file', 'list'),
  ('GADMIN', 'file', 'list'),
  ('GSTUDENT', 'file', 'detail'),
  ('GMERCHANT', 'file', 'detail'),
  ('GRIDER', 'file', 'detail'),
  ('GADMIN', 'file', 'detail'),
  ('GSTUDENT', 'file', 'download'),
  ('GMERCHANT', 'file', 'download'),
  ('GRIDER', 'file', 'download'),
  ('GADMIN', 'file', 'download'),
  ('GSTUDENT', 'file', 'delete'),
  ('GMERCHANT', 'file', 'delete'),
  ('GRIDER', 'file', 'delete'),
  ('GADMIN', 'file', 'delete'),
  ('GMERCHANT', 'merchantorder', 'list'),
  ('GMERCHANT', 'merchantorder', 'stats'),
  ('GMERCHANT', 'merchantorder', 'trend'),
  ('GMERCHANT', 'merchantorder', 'accept'),
  ('GMERCHANT', 'merchantorder', 'ready'),
  ('GMERCHANT', 'merchantorder', 'reject'),
  ('GSTUDENT', 'order', 'create'),
  ('GSTUDENT', 'order', 'myOrders'),
  ('GMERCHANT', 'order', 'myOrders'),
  ('GRIDER', 'order', 'myOrders'),
  ('GADMIN', 'order', 'myOrders'),
  ('GSTUDENT', 'order', 'detail'),
  ('GMERCHANT', 'order', 'detail'),
  ('GRIDER', 'order', 'detail'),
  ('GADMIN', 'order', 'detail'),
  ('GSTUDENT', 'order', 'cancel'),
  ('GMERCHANT', 'order', 'confirmPickup'),
  ('GSTUDENT', 'order', 'confirmPickup'),
  ('GSTUDENT', 'rank', 'hotDishes'),
  ('GMERCHANT', 'rank', 'hotDishes'),
  ('GRIDER', 'rank', 'hotDishes'),
  ('GADMIN', 'rank', 'hotDishes'),
  ('GSTUDENT', 'rank', 'hotShops'),
  ('GMERCHANT', 'rank', 'hotShops'),
  ('GRIDER', 'rank', 'hotShops'),
  ('GADMIN', 'rank', 'hotShops'),
  ('GSTUDENT', 'rank', 'rebuild'),
  ('GMERCHANT', 'rank', 'rebuild'),
  ('GRIDER', 'rank', 'rebuild'),
  ('GADMIN', 'rank', 'rebuild'),
  ('GMERCHANT', 'merchantreview', 'list'),
  ('GMERCHANT', 'merchantreview', 'reply'),
  ('GMERCHANT', 'merchantreview', 'tags'),
  ('GMERCHANT', 'merchantreview', 'overview'),
  ('GSTUDENT', 'review', 'submit'),
  ('GSTUDENT', 'review', 'list'),
  ('GMERCHANT', 'review', 'list'),
  ('GRIDER', 'review', 'list'),
  ('GADMIN', 'review', 'list'),
  ('GMERCHANT', 'merchantshop', 'myShop'),
  ('GMERCHANT', 'merchantshop', 'update'),
  ('GMERCHANT', 'merchantshop', 'updateStatus'),
  ('GSTUDENT', 'shop', 'list'),
  ('GMERCHANT', 'shop', 'list'),
  ('GRIDER', 'shop', 'list'),
  ('GADMIN', 'shop', 'list'),
  ('GSTUDENT', 'shop', 'detail'),
  ('GMERCHANT', 'shop', 'detail'),
  ('GRIDER', 'shop', 'detail'),
  ('GADMIN', 'shop', 'detail'),
  ('GSTUDENT', 'shop', 'dishes'),
  ('GMERCHANT', 'shop', 'dishes'),
  ('GRIDER', 'shop', 'dishes'),
  ('GADMIN', 'shop', 'dishes'),
  ('GSTUDENT', 'auth', 'roles'),
  ('GMERCHANT', 'auth', 'roles'),
  ('GRIDER', 'auth', 'roles'),
  ('GADMIN', 'auth', 'roles'),
  ('GSTUDENT', 'auth', 'login'),
  ('GMERCHANT', 'auth', 'login'),
  ('GRIDER', 'auth', 'login'),
  ('GADMIN', 'auth', 'login'),
  ('GSTUDENT', 'auth', 'register'),
  ('GMERCHANT', 'auth', 'register'),
  ('GRIDER', 'auth', 'register'),
  ('GADMIN', 'auth', 'register'),
  ('GSTUDENT', 'auth', 'logout'),
  ('GMERCHANT', 'auth', 'logout'),
  ('GRIDER', 'auth', 'logout'),
  ('GADMIN', 'auth', 'logout'),
  ('GSTUDENT', 'user', 'profile'),
  ('GMERCHANT', 'user', 'profile'),
  ('GRIDER', 'user', 'profile'),
  ('GADMIN', 'user', 'profile'),
  ('GSTUDENT', 'user', 'dietProfile'),
  ('GSTUDENT', 'user', 'updateDietProfile'),
  ('GSTUDENT', 'user', 'addressList'),
  ('GSTUDENT', 'user', 'saveAddress'),
  ('GSTUDENT', 'user', 'deleteAddress');

-- 菜品图像识别：上传单菜品图片识别（拍照识菜），四个内置组都可用
INSERT IGNORE INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT', 'dishvision', 'recognize'),
  ('GMERCHANT', 'dishvision', 'recognize'),
  ('GRIDER', 'dishvision', 'recognize'),
  ('GADMIN', 'dishvision', 'recognize');

-- 配送轨迹（DeliveryTrackController.track）
DELETE FROM sys_group_priv WHERE module='deliverytrack' AND method='track';
INSERT INTO sys_group_priv (group_id, module, method) VALUES
  ('GSTUDENT','deliverytrack','track'),
  ('GMERCHANT','deliverytrack','track'),
  ('GRIDER','deliverytrack','track'),
  ('GADMIN','deliverytrack','track');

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

-- 群聊接口权限（群聊升级脚本的同一份权限，确保只跑 seed 也不缺）
DELETE FROM sys_group_priv WHERE module='chat' AND method='createGroup';
INSERT INTO sys_group_priv (group_id, module, method) VALUES ('GSTUDENT','chat','createGroup'),('GMERCHANT','chat','createGroup'),('GRIDER','chat','createGroup'),('GADMIN','chat','createGroup');
DELETE FROM sys_group_priv WHERE module='chat' AND method='myGroups';
INSERT INTO sys_group_priv (group_id, module, method) VALUES ('GSTUDENT','chat','myGroups'),('GMERCHANT','chat','myGroups'),('GRIDER','chat','myGroups'),('GADMIN','chat','myGroups');
DELETE FROM sys_group_priv WHERE module='chat' AND method='groupCandidates';
INSERT INTO sys_group_priv (group_id, module, method) VALUES ('GSTUDENT','chat','groupCandidates'),('GMERCHANT','chat','groupCandidates'),('GRIDER','chat','groupCandidates'),('GADMIN','chat','groupCandidates');
DELETE FROM sys_group_priv WHERE module='chat' AND method='groupDetail';
INSERT INTO sys_group_priv (group_id, module, method) VALUES ('GSTUDENT','chat','groupDetail'),('GMERCHANT','chat','groupDetail'),('GRIDER','chat','groupDetail'),('GADMIN','chat','groupDetail');
DELETE FROM sys_group_priv WHERE module='chat' AND method='addGroupMembers';
INSERT INTO sys_group_priv (group_id, module, method) VALUES ('GSTUDENT','chat','addGroupMembers'),('GMERCHANT','chat','addGroupMembers'),('GRIDER','chat','addGroupMembers'),('GADMIN','chat','addGroupMembers');
DELETE FROM sys_group_priv WHERE module='chat' AND method='leaveGroup';
INSERT INTO sys_group_priv (group_id, module, method) VALUES ('GSTUDENT','chat','leaveGroup'),('GMERCHANT','chat','leaveGroup'),('GRIDER','chat','leaveGroup'),('GADMIN','chat','leaveGroup');
DELETE FROM sys_group_priv WHERE module='chat' AND method='supportRoom';
INSERT INTO sys_group_priv (group_id, module, method) VALUES ('GSTUDENT','chat','supportRoom'),('GMERCHANT','chat','supportRoom'),('GRIDER','chat','supportRoom'),('GADMIN','chat','supportRoom');
DELETE FROM sys_group_priv WHERE module='chat' AND method='read';
INSERT INTO sys_group_priv (group_id, module, method) VALUES ('GSTUDENT','chat','read'),('GMERCHANT','chat','read'),('GRIDER','chat','read'),('GADMIN','chat','read');
