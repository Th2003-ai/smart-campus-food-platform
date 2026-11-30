-- 订单实时聊天消息表
-- 聊天室按订单聚合：学生、商户、骑手三方围绕同一笔订单沟通
CREATE TABLE IF NOT EXISTS chat_message (
    id           VARCHAR(32)  NOT NULL COMMENT '消息ID',
    order_id     VARCHAR(64)  NOT NULL COMMENT '会话ID：订单ID，或客服 SUPPORT:{userId}',
    from_user_id VARCHAR(32)  NOT NULL COMMENT '发送人ID',
    from_role    VARCHAR(20)  NOT NULL COMMENT '发送人角色：STUDENT/MERCHANT/RIDER/ADMIN',
    msg_type     TINYINT      NOT NULL DEFAULT 1 COMMENT '消息类型：1文本 2图片',
    recalled     TINYINT      NOT NULL DEFAULT 0 COMMENT '是否撤回：0否 1是',
    content      VARCHAR(500) NOT NULL COMMENT '消息内容；图片消息存文件ID',
    create_time  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '发送时间',
    PRIMARY KEY (id),
    KEY idx_order_time (order_id, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='订单实时聊天消息表';