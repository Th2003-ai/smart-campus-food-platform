package com.campus.delivery.modules.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 聊天已读位点。
 *
 * <p>未读数 = 该会话中 createTime &gt; lastReadTime 且不是自己发的消息数。
 * 没有记录时视为全部未读。
 */
@Data
@TableName("chat_read")
public class ChatRead implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    private String userId;

    /** 订单ID 或 SUPPORT:{userId} */
    private String roomId;

    private LocalDateTime lastReadTime;
}
