package com.campus.delivery.modules.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 群聊。
 *
 * <p>房间 ID 约定 {@code GRP: + id}，消息仍落在 {@code chat_message}，
 * 复用订单聊天那套发送/推送/已读逻辑，群聊只解决「谁在这个房间」。
 */
@Data
@TableName("chat_group")
public class ChatGroup {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    /** 群名 */
    private String name;

    /** 群主（sys_user.id） */
    private String ownerId;

    private LocalDateTime createTime;
}
