-- 补充客服知识库：收货地址、辣度备注（2026-12-16）
-- 原先没有收货地址知识，AI 不可用时 MySQL 全文检索会误匹配到“忘记密码”条目
USE campus_ai_delivery;

INSERT INTO knowledge_base (id, category, question, answer, keywords, hit_count, status) VALUES
('K00000000000000000000000000007', '个人中心', '如何修改收货地址？',
 '进入学生端「个人中心」→「收货地址」，可以新增、修改或删除地址，并设置默认地址；下单结算时也可以直接选择或新增收货地址。',
 '修改地址,收货地址,改地址,地址,个人中心,删除地址,默认地址', 0, 1),
('K00000000000000000000000000008', '点餐', '可以少放辣吗？',
 '下单时可在订单备注中填写「少辣 / 不放辣」，或通过订单沟通联系商家说明；如果收到餐后口味不符，可以申请售后或联系客服。',
 '少辣,不放辣,辣度,口味,备注,忌口', 0, 1)
ON DUPLICATE KEY UPDATE
 question = VALUES(question), answer = VALUES(answer), keywords = VALUES(keywords), status = 1;
