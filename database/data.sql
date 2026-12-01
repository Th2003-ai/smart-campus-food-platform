-- =====================================================================
--  智能 AI 校园外卖平台 · 初始化数据脚本
--  执行前提：已执行 schema.sql
--
--  【重要】演示账号密码说明
--    密码列在下方统一写入占位符，不在此处伪造哈希值。
--    后端以 dev profile 启动时，DevDataInitializer 会把密码为空的演示账号
--    初始化为各角色预设口令的 BCrypt 密文（四个角色口令各不相同，见 database/README.md）。
--    如需手动生成密文：运行 backend 中 common/util/PasswordGenerator 的 main 方法，
--    把明文口令作为参数传入（不传参数会打印用法提示）。
-- =====================================================================

USE campus_ai_delivery;
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. 演示账号（密码占位，由 DevDataInitializer 生成 BCrypt 密文）
-- ---------------------------------------------------------------------
INSERT INTO sys_user (id, username, password, role, nickname, phone, status) VALUES
('U000000000000000000000000000001', '20210001',   '', 'STUDENT',  '演示学生', '13800000001', 1),
('U000000000000000000000000000002', '13900000001', '', 'MERCHANT', '演示商户', '13900000001', 1),
('U000000000000000000000000000003', '13700000001', '', 'RIDER',    '演示骑手', '13700000001', 1),
('U000000000000000000000000000004', 'admin',        '', 'ADMIN',    '系统管理员', '13600000001', 1);

-- 用户-角色关联（多对多）：演示账号各有一个主角色；需要多角色时再加行
INSERT INTO sys_user_role (id, user_id, role_code, primary_flag) VALUES
('UR000000000000000000000000000001', 'U000000000000000000000000000001', 'STUDENT',  1),
('UR000000000000000000000000000002', 'U000000000000000000000000000002', 'MERCHANT', 1),
('UR000000000000000000000000000003', 'U000000000000000000000000000003', 'RIDER',    1),
('UR000000000000000000000000000004', 'U000000000000000000000000000004', 'ADMIN',    1);

INSERT INTO student (id, user_id, student_no, real_name, college, grade, balance) VALUES
('S000000000000000000000000000001', 'U000000000000000000000000000001', '20210001', '演示学生', '计算机学院', '2021级', 200.00);

INSERT INTO diet_profile (id, user_id, diet_goal, taste_preference, allergy_foods) VALUES
('D000000000000000000000000000001', 'U000000000000000000000000000001', 1, '清淡,不辣', '香菜,花生');

INSERT INTO merchant (id, user_id, merchant_name, contact_name, contact_phone, audit_status, audit_time) VALUES
('M000000000000000000000000000001', 'U000000000000000000000000000002', '西苑教工餐厅', '演示商户', '13900000001', 1, NOW());

INSERT INTO rider (id, user_id, real_name, vehicle_type, work_status, audit_status) VALUES
('R000000000000000000000000000001', 'U000000000000000000000000000003', '演示骑手', '电动车', 1, 1);

INSERT INTO admin (id, user_id, real_name, admin_level) VALUES
('A000000000000000000000000000001', 'U000000000000000000000000000004', '系统管理员', 2);

-- 演示地址
INSERT INTO user_address (id, user_id, receiver, phone, campus_area, building, detail, is_default) VALUES
('AD00000000000000000000000000001', 'U000000000000000000000000000001', '演示学生', '13800000001', '四川师范大学成龙校区', '8号宿舍楼', '302室', 1);

-- ---------------------------------------------------------------------
-- 2. 角色与角色权限（RBAC）
--    角色是数据（sys_role），新增角色只需插一行，不用改代码
-- ---------------------------------------------------------------------
INSERT INTO sys_role (code, name, description, sort, builtin, status, allow_register, portal, home_path) VALUES
('STUDENT',  '学生',   '学生端用户：浏览、下单、评价、查看饮食报告', 10, 1, 1, 1, 'STUDENT',  '/student/home'),
('MERCHANT', '商户',   '商户端用户：管理店铺、菜品、订单与评价',     20, 1, 1, 1, 'MERCHANT', '/merchant/dashboard'),
('RIDER',    '骑手',   '骑手端用户：抢单、取餐与配送',               30, 1, 1, 1, 'RIDER',    '/rider/hall'),
('ADMIN',    '管理员', '管理端用户：审核、配置、角色与权限管理',     40, 1, 1, 0, 'ADMIN',    '/admin/dashboard');

INSERT INTO sys_role_permission (id, role, permission, data_scope) VALUES
('P00000000000000000000000000001', 'STUDENT',  'shop:read',        'ALL'),
('P00000000000000000000000000002', 'STUDENT',  'order:write',      'SELF'),
('P00000000000000000000000000003', 'STUDENT',  'order:read',       'SELF'),
('P00000000000000000000000000004', 'STUDENT',  'review:write',     'SELF'),
('P00000000000000000000000000005', 'STUDENT',  'ai:use',           'SELF'),
('P00000000000000000000000000006', 'MERCHANT', 'dish:write',       'SHOP'),
('P00000000000000000000000000007', 'MERCHANT', 'dish:read',        'SHOP'),
('P00000000000000000000000000008', 'MERCHANT', 'order:read',       'SHOP'),
('P00000000000000000000000000009', 'MERCHANT', 'order:transit',    'SHOP'),
('P00000000000000000000000000010', 'MERCHANT', 'review:reply',     'SHOP'),
('P00000000000000000000000000011', 'MERCHANT', 'ai:business',      'SHOP'),
('P00000000000000000000000000012', 'RIDER',    'rider:hall',       'ALL'),
('P00000000000000000000000000013', 'RIDER',    'rider:grab',       'SELF'),
('P00000000000000000000000000014', 'RIDER',    'delivery:transit', 'SELF'),
('P00000000000000000000000000015', 'ADMIN',    'admin:all',        'ALL');

-- ---------------------------------------------------------------------
-- 3. 店铺分类
-- ---------------------------------------------------------------------
INSERT INTO shop_category (id, name, sort, status) VALUES
('SC0000000000000000000000000001', '早餐', 1, 1),
('SC0000000000000000000000000002', '正餐', 2, 1),
('SC0000000000000000000000000003', '奶茶', 3, 1),
('SC0000000000000000000000000004', '夜宵', 4, 1),
('SC0000000000000000000000000005', '水果', 5, 1);

-- ---------------------------------------------------------------------
-- 4. 店铺（演示：1 家）
-- ---------------------------------------------------------------------
INSERT INTO shop (id, merchant_id, category_id, shop_name, description, address, phone, open_time,
                  business_status, min_price, delivery_fee, delivery_time, score, monthly_sales, notice) VALUES
('SH0000000000000000000000000001', 'M000000000000000000000000000001', 'SC0000000000000000000000000002',
 '西苑教工餐厅', '校园食堂·西苑，家常菜与教工窗口', '四川师范大学成龙校区西苑',
 '13900000001', '07:00-21:00', 1, 15.00, 2.00, 25, 4.80, 1260, '今日招牌菜 8 折，欢迎光临。');

-- ---------------------------------------------------------------------
-- 5. 菜品分类与菜品（演示：4 道，字段含 ingredients / tags，供 AI 语义匹配与过敏原过滤）
-- ---------------------------------------------------------------------
INSERT INTO dish_category (id, shop_id, name, sort, status) VALUES
('DC0000000000000000000000000001', 'SH0000000000000000000000000001', '热销', 1, 1),
('DC0000000000000000000000000002', 'SH0000000000000000000000000001', '主食', 2, 1),
('DC0000000000000000000000000003', 'SH0000000000000000000000000001', '小吃', 3, 1),
('DC0000000000000000000000000004', 'SH0000000000000000000000000001', '饮品', 4, 1);

INSERT INTO dish (id, shop_id, category_id, dish_name, price, description, tags, ingredients, stock, status, monthly_sales, score) VALUES
('DI0000000000000000000000000001', 'SH0000000000000000000000000001', 'DC0000000000000000000000000001',
 '清炒时蔬盖饭', 12.00, '少油少盐，青菜为主，适合减脂人群的清淡主食。', '清淡,低脂,不辣,减脂友好', '青菜,米饭,胡萝卜', 80, 1, 320, 4.90),
('DI0000000000000000000000000002', 'SH0000000000000000000000000001', 'DC0000000000000000000000000001',
 '番茄鸡蛋盖饭', 13.00, '家常番茄炒蛋配米饭，酸甜口味，不辣。', '不辣,家常,高蛋白', '番茄,鸡蛋,米饭', 60, 1, 280, 4.80),
('DI0000000000000000000000000003', 'SH0000000000000000000000000001', 'DC0000000000000000000000000002',
 '红烧牛肉面', 18.00, '大块牛肉，汤浓味足，微辣。', '微辣,重口,汤面', '牛肉,面条,香菜', 40, 1, 210, 4.70),
('DI0000000000000000000000000004', 'SH0000000000000000000000000001', 'DC0000000000000000000000000004',
 '现磨豆浆', 4.00, '无糖现磨，温热，适合早餐。', '无糖,清淡,早餐', '黄豆', 200, 1, 500, 4.85);

INSERT INTO dish_spec (id, dish_id, spec_name, price_diff, sort) VALUES
('DS0000000000000000000000000001', 'DI0000000000000000000000000001', '标准份', 0.00, 1),
('DS0000000000000000000000000002', 'DI0000000000000000000000000001', '大份', 3.00, 2),
('DS0000000000000000000000000003', 'DI0000000000000000000000000003', '微辣', 0.00, 1),
('DS0000000000000000000000000004', 'DI0000000000000000000000000003', '中辣', 0.00, 2);

-- ---------------------------------------------------------------------
-- 6. 客服知识库
-- ---------------------------------------------------------------------
INSERT INTO knowledge_base (id, category, question, answer, keywords, status) VALUES
('K00000000000000000000000000001', '订单', '订单多久能送到？',
 '下单后商户接单备餐，骑手取餐配送，校园内一般 20-30 分钟送达。可在订单详情页查看实时状态。', '多久,送达,时间,配送', 1),
('K00000000000000000000000000002', '订单', '怎么取消订单？',
 '订单处于「待接单」状态时可以在订单详情页直接取消；已接单后请联系商家协商，或提交客服工单。', '取消,退单,不想要了', 1),
('K00000000000000000000000000003', '退款', '模拟支付怎么退款？',
 '本项目为课程原型，支付为模拟流程。拒单或取消后系统会把模拟支付状态置为已退款，余额支付会原路退回余额。', '退款,退钱,模拟支付', 1),
('K00000000000000000000000000004', '配送', '怎么联系骑手？',
 '订单进入配送中状态后，订单详情页会展示骑手信息，可一键拨打骑手电话。', '联系骑手,骑手电话,配送', 1),
('K00000000000000000000000000005', '账号', '忘记密码怎么办？',
 '请联系平台管理员在管理后台重置密码，重置后请及时修改。', '忘记密码,重置密码,登录不了', 1),
('K00000000000000000000000000006', 'AI 点餐', 'AI 点餐怎么用？',
 '在首页点击 AI 点餐入口，用一句话描述需求，例如「我想吃清淡不辣的晚饭，不要香菜」，系统会结合你的饮食档案推荐菜品。', 'AI点餐,智能点餐,自然语言', 1);

-- ---------------------------------------------------------------------
-- 7. 系统配置（大模型 Key 请勿写在此处，改到 ai_config 表或本地配置）
-- ---------------------------------------------------------------------
INSERT INTO sys_config (id, config_key, config_value, remark) VALUES
('CF0000000000000000000000000001', 'order.auto.cancel.minutes', '15', '待接单超过 N 分钟自动取消'),
('CF0000000000000000000000000002', 'rider.max.delivering', '3', '骑手同时最大接单数'),
('CF0000000000000000000000000003', 'ai.chat.context.rounds', '6', '智能客服上下文保留轮数（滑动窗口）'),
('CF0000000000000000000000000004', 'ai.request.timeout.ms', '15000', '大模型请求超时时间'),
('CF0000000000000000000000000005', 'delivery.fee.default', '2.00', '默认配送费');

-- 大模型配置：api_key 为占位符，请由管理员在后台填写真实密钥
INSERT INTO ai_config (id, provider, api_url, model_name, api_key, temperature, max_tokens, is_default, status) VALUES
('AI0000000000000000000000000001', 'openai-compatible', 'https://api.example.com/v1/chat/completions',
 'your-model-name', 'PLEASE_SET_API_KEY_IN_ADMIN_CONSOLE', 0.70, 2048, 1, 1);

-- ---------------------------------------------------------------------
-- 8. 首页轮播图（占位，图片请上传到对象存储后替换 URL）
-- ---------------------------------------------------------------------
INSERT INTO banner (id, title, image_url, sort, status) VALUES
('B00000000000000000000000000001', 'AI 一句话点餐', '/static/banner/ai-order.png', 1, 1),
('B00000000000000000000000000002', '校园热门菜品', '/static/banner/hot-dish.png', 2, 1);

-- ---------------------------------------------------------------------
-- 9. 系统菜单权限树（任务2：树形数据结构可视化，parent_id 自引用，三层）
--    目录(0) → 菜单(1) → 按钮(2)；parent_id='0' 为根节点
-- ---------------------------------------------------------------------
INSERT INTO sys_menu (id, parent_id, menu_name, menu_type, path, component, perms, icon, sort, visible, status) VALUES
('100',  '0',   '学生端',       0, NULL, NULL, NULL, 'User',          10, 1, 1),
('101',  '100', '首页点餐',     1, '/student/home',    'views/student/Home',     NULL, 'Dish',          10, 1, 1),
('102',  '100', '购物车',       1, '/student/cart',    'views/student/Cart',     NULL, 'ShoppingCart',  20, 1, 1),
('103',  '100', '我的订单',     1, '/student/orders',  'views/student/Orders',   NULL, 'List',          30, 1, 1),
('1031', '103', '去评价',       2, NULL, NULL, 'student:order:comment', NULL, 10, 1, 1),
('1032', '103', '申请售后',     2, NULL, NULL, 'student:order:refund',  NULL, 20, 1, 1),
('104',  '100', '饮食画像',     1, '/student/profile', 'views/student/Profile',  NULL, 'Food',          40, 1, 1),
('105',  '100', '个人中心',     1, '/student/me',      'views/student/Me',       NULL, 'UserFilled',    50, 1, 1),
('200',  '0',   '商户端',       0, NULL, NULL, NULL, 'Shop',          20, 1, 1),
('201',  '200', '店铺管理',     1, '/merchant/shop',       'views/merchant/Shop',     NULL, 'Shop',           10, 1, 1),
('202',  '200', '菜品管理',     1, '/merchant/dish',       'views/merchant/Dish',     NULL, 'Dish',           20, 1, 1),
('2021', '202', '上架菜品',     2, NULL, NULL, 'dish:create', NULL, 10, 1, 1),
('2022', '202', '库存调整',     2, NULL, NULL, 'dish:stock',  NULL, 20, 1, 1),
('203',  '200', '订单处理',     1, '/merchant/orders',     'views/merchant/Orders',   NULL, 'Tickets',        30, 1, 1),
('2031', '203', '接单',         2, NULL, NULL, 'order:accept', NULL, 10, 1, 1),
('2032', '203', '出餐',         2, NULL, NULL, 'order:ready',  NULL, 20, 1, 1),
('204',  '200', '评价管理',     1, '/merchant/reviews',    'views/merchant/Reviews',  NULL, 'ChatDotRound',   40, 1, 1),
('205',  '200', 'AI经营分析',   1, '/merchant/ai-analysis','views/merchant/AiAnalysis', NULL, 'TrendCharts',  50, 1, 1),
('300',  '0',   '骑手端',       0, NULL, NULL, NULL, 'Bicycle',       30, 1, 1),
('301',  '300', '订单大厅',     1, '/rider/hall',       'views/rider/Hall',       NULL, 'Flag',           10, 1, 1),
('302',  '300', '我的配送',     1, '/rider/delivering', 'views/rider/Delivering', NULL, 'Bicycle',        20, 1, 1),
('303',  '300', '收入统计',     1, '/rider/income',     'views/rider/Income',     NULL, 'Wallet',         30, 1, 1),
('400',  '0',   '管理端',       0, NULL, NULL, NULL, 'Setting',       40, 1, 1),
('401',  '400', '商户审核',     1, '/admin/audit-merchant', 'views/admin/AuditMerchant', NULL, 'CircleCheck', 10, 1, 1),
('4011', '401', '审核通过',     2, NULL, NULL, 'admin:audit:pass',   NULL, 10, 1, 1),
('4012', '401', '审核驳回',     2, NULL, NULL, 'admin:audit:reject', NULL, 20, 1, 1),
('402',  '400', '骑手审核',     1, '/admin/audit-rider',    'views/admin/AuditRider',    NULL, 'Avatar',      20, 1, 1),
('4021', '402', '审核通过',     2, NULL, NULL, 'admin:rider:pass',   NULL, 10, 1, 1),
('4022', '402', '审核驳回',     2, NULL, NULL, 'admin:rider:reject', NULL, 20, 1, 1),
('403',  '400', '数据看板',     1, '/admin/dashboard',  'views/admin/Dashboard', NULL, 'DataAnalysis',   30, 1, 1),
('404',  '400', '客服工单',     1, '/admin/tickets',    'views/admin/Tickets',   NULL, 'Service',        40, 1, 1),
('405',  '400', '系统管理',     0, NULL, NULL, NULL, 'Tools',         50, 1, 1),
('4051', '405', '菜单管理',     1, '/admin/menu',       'views/admin/MenuTree',  NULL, 'Menu',          10, 1, 1),
('4052', '405', '权限配置',     1, '/admin/permission', 'views/admin/Permission',NULL, 'Lock',          20, 1, 1);
