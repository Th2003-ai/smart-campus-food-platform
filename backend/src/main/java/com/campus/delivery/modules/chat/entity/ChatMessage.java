package com.campus.delivery.modules.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 订单聊天消息。聊天室以订单为维度：学生、商户、骑手三方围绕一笔订单沟通。
 *
 * <p>写入走 WebSocket（{@code /ws/order} 的 CHAT 帧），读取走
 * {@code GET /api/chat/{orderId}/messages}，历史消息落库便于断线重连后补齐。
 */
@Data
@TableName("chat_message")
public class ChatMessage implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    /** 订单ID，即聊天室ID */
    private String orderId;

    /** 发送人ID */
    private String fromUserId;

    /** 发送人角色：STUDENT / MERCHANT / RIDER / ADMIN */
    private String fromRole;

    /** 发送人显示名快照（发送时取昵称，用户改名不影响历史消息） */
    private String fromUserName;

    /** 消息类型：1 文本 / 2 图片（图片时 content 存文件ID） */
    private Integer msgType;

    /** 消息内容，最长 500 字；图片消息存文件ID */
    private String content;

    /** 是否撤回：0 否 / 1 是（撤回后内容清空，保留记录占位） */
    private Integer recalled;

    /** 对方是否已读（查询历史时填充，不落库） */
    @TableField(exist = false)
    private Boolean readByOther;

    private LocalDateTime createTime;
}