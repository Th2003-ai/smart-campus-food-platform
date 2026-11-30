package com.campus.delivery.modules.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/** 客服会话分配（转接）：一个客服会话一条。 */
@Data
@TableName("chat_session")
public class ChatSession implements Serializable {

    @TableId(value = "room_id", type = IdType.INPUT)
    private String roomId;

    /** 当前负责人（管理员ID） */
    private String assigneeId;

    /** 0 进行中 / 1 已结束 */
    private Integer status;

    private LocalDateTime updateTime;
}
