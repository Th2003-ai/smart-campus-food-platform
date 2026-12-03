-- 用户行为采集：浏览 / 加购 / 下单 / 收藏
-- 用途：Flink 实时热度统计（topic t.behavior）与离线热门榜回溯分析
CREATE TABLE IF NOT EXISTS user_behavior (
    id           VARCHAR(32) NOT NULL COMMENT '主键',
    user_id      VARCHAR(32) NOT NULL COMMENT '用户ID',
    role         VARCHAR(20)          DEFAULT NULL COMMENT '角色：STUDENT/MERCHANT/RIDER',
    dish_id      VARCHAR(32)          DEFAULT NULL COMMENT '菜品ID',
    shop_id      VARCHAR(32)          DEFAULT NULL COMMENT '店铺ID',
    action       VARCHAR(20) NOT NULL COMMENT '行为：VIEW/ADD_CART/ORDER/FAVORITE',
    create_time  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
    PRIMARY KEY (id),
    KEY idx_user_time (user_id, create_time),
    KEY idx_dish_time (dish_id, create_time),
    KEY idx_action_time (action, create_time)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='用户行为采集';