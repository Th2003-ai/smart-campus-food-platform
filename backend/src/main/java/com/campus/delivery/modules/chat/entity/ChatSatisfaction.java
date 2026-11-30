package com.campus.delivery.modules.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/** 客服满意度评价：每个客服会话一条。 */
@Data
@TableName("chat_satisfaction")
public class ChatSatisfaction implements Serializable {

    @TableId(value = "room_id", type = IdType.INPUT)
    private String roomId;

    private String userId;

    /** 1-5 星 */
    private Integer score;

    private String comment;

    private LocalDateTime createTime;
}
