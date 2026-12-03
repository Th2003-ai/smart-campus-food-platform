package com.campus.delivery.modules.behavior.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 用户行为记录。采集浏览、加购、下单、收藏四类事件。
 *
 * <p>写入即落库（可回溯分析），同时投递 Kafka topic {@code t.behavior}，
 * 由 Flink 作业做 30 秒滚动窗口的热度统计，结果写回 Redis
 * {@code cache:dish:hot:flink}。
 */
@Data
@TableName("user_behavior")
public class UserBehavior implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    private String userId;

    /** STUDENT / MERCHANT / RIDER */
    private String role;

    private String dishId;

    private String shopId;

    /** VIEW / ADD_CART / ORDER / FAVORITE */
    private String action;

    private LocalDateTime createTime;
}
