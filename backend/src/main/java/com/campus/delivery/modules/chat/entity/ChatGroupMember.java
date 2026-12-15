package com.campus.delivery.modules.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 群成员 */
@Data
@TableName("chat_group_member")
public class ChatGroupMember {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    private String groupId;

    /** 成员（sys_user.id） */
    private String userId;

    /** 入群时的角色编码 */
    private String role;

    private LocalDateTime joinTime;
}
