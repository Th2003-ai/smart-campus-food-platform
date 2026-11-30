package com.campus.delivery.modules.chat.controller;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.chat.entity.ChatMessage;
import com.campus.delivery.modules.chat.service.ChatService;
import com.campus.delivery.security.RequiresRole;
import com.campus.delivery.security.UserContext;
import com.campus.delivery.websocket.OrderNotifyHandler;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 订单聊天接口。
 *
 * <p>实时收发走 WebSocket（{@code /ws/order} 的 CHAT 帧），这里提供历史消息与 REST 兜底发送：
 * WebSocket 断线时前端仍能靠它补发，不依赖连接状态。
 */
@RestController
@RequestMapping("/chat")
@RequiredArgsConstructor
public class ChatController {

    private final ChatService chatService;
    private final OrderNotifyHandler orderNotifyHandler;

    /** 拉取聊天记录（订单会话：仅参与者；客服会话：本人或管理员） */
    @Operation(summary = "聊天记录", description = "roomId 可以是订单ID，也可以是客服会话ID（SUPPORT:用户ID）")
    @GetMapping("/{roomId}/messages")
    public Result<List<ChatMessage>> history(@PathVariable String roomId) {
        return Result.ok(chatService.history(roomId, UserContext.getUserId(), UserContext.getRole()));
    }

    /** 我的客服会话房间（学生/商户/骑手都可用） */
    @Operation(summary = "我的客服会话", description = "返回当前登录用户的客服房间ID与已评价信息")
    @GetMapping("/support")
    public Result<Map<String, Object>> supportRoom() {
        return Result.ok(chatService.supportInfo(UserContext.getUserId()));
    }

    /** 管理端：客服会话列表 */
    @Operation(summary = "客服会话列表（管理端）", description = "按最后一条消息倒序，仅返回有消息的会话")
    @RequiresRole("ADMIN")
    @GetMapping("/support/rooms")
    public Result<List<Map<String, Object>>> supportRooms() {
        return Result.ok(chatService.supportRooms());
    }

    /** 未读消息汇总（用于导航角标） */
    @Operation(summary = "未读消息汇总", description = "total 总数 + rooms 每个会话的未读数")
    @GetMapping("/unread")
    public Result<Map<String, Object>> unread() {
        return Result.ok(chatService.unreadSummary(UserContext.getUserId(), UserContext.getRole()));
    }

    /** 标记会话已读 */
    @Operation(summary = "标记会话已读", description = "进入聊天页/收到新消息时调用，清零该会话未读")
    @PostMapping("/{roomId}/read")
    public Result<Void> read(@PathVariable String roomId) {
        chatService.markRead(roomId, UserContext.getUserId());
        return Result.ok();
    }

    /** 撤回消息（本人、2 分钟内） */
    @Operation(summary = "撤回消息", description = "只能撤回自己发的、2 分钟内的消息")
    @PostMapping("/{roomId}/messages/{messageId}/recall")
    public Result<ChatMessage> recall(@PathVariable String roomId, @PathVariable String messageId) {
        ChatMessage message = chatService.recall(roomId, messageId, UserContext.getUserId());
        orderNotifyHandler.pushRecall(roomId, messageId);
        return Result.ok(message);
    }

    /** 转接客服会话（管理端） */
    @Operation(summary = "转接客服会话", description = "仅管理员；body: {toUserId}")
    @RequiresRole("ADMIN")
    @PostMapping("/support/{roomId}/transfer")
    public Result<ChatMessage> transfer(@PathVariable String roomId,
                                        @RequestBody Map<String, String> body) {
        ChatMessage system = chatService.transfer(roomId, body.get("toUserId"), UserContext.getUserId());
        orderNotifyHandler.pushChat(roomId, system);
        return Result.ok(system);
    }

    /** 满意度评价（客服会话所属用户） */
    @Operation(summary = "满意度评价", description = "仅客服会话所属用户；body: {score:1-5, comment}")
    @PostMapping("/support/{roomId}/rate")
    public Result<Void> rate(@PathVariable String roomId, @RequestBody Map<String, String> body) {
        Integer score = body.get("score") == null ? null : Integer.valueOf(body.get("score"));
        chatService.rate(roomId, UserContext.getUserId(), score, body.get("comment"));
        return Result.ok();
    }

    /** REST 兜底发送（正常走 WebSocket，这里给断线场景与联调用） */
    @PostMapping("/{roomId}/messages")
    public Result<ChatMessage> send(@PathVariable String roomId,
                                    @RequestBody Map<String, String> body) {
        Integer msgType = null;
        if (body.get("msgType") != null) {
            try {
                msgType = Integer.valueOf(body.get("msgType"));
            } catch (NumberFormatException ignore) {
                msgType = 1;
            }
        }
        ChatMessage message = chatService.send(
                roomId, UserContext.getUserId(), UserContext.getRole(),
                body.get("content"), msgType);
        return Result.ok(message);
    }
}