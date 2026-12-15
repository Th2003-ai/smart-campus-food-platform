package com.campus.delivery.websocket;

import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.chat.entity.ChatMessage;
import com.campus.delivery.modules.chat.service.ChatService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 订单与抢单消息推送处理器（需求文档 5.6.6 难点六）。
 *
 * <p>连接地址：{@code ws://localhost:8080/api/ws/order?token=<jwt>&role=<ROLE>&userId=<id>}
 *
 * <p>推送场景：
 * <ul>
 *   <li>学生：自己订单的状态变更</li>
 *   <li>商户：本店新订单提醒</li>
 *   <li>骑手：订单大厅新单广播</li>
 * </ul>
 *
 * <p>可靠性：关键状态变更采用「WebSocket 推送 + 前端轮询」双通道，
 * 断线后前端调用订单列表接口即可恢复状态。
 */
@Slf4j
@Component
@lombok.RequiredArgsConstructor
public class OrderNotifyHandler extends TextWebSocketHandler {

    /** userId -> 该用户的全部连接（同一账号可能多端登录） */
    private static final Map<String, Set<WebSocketSession>> USER_SESSIONS = new ConcurrentHashMap<>();

    /** role -> 该角色的全部连接（用于骑手大厅广播） */
    private static final Map<String, Set<WebSocketSession>> ROLE_SESSIONS = new ConcurrentHashMap<>();

    /** LocalDateTime 需要 JavaTime 模块，否则聊天消息序列化会抛 InvalidDefinitionException */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private final com.campus.delivery.modules.delivery.service.RiderOnlineService riderOnlineService;

    private final ChatService chatService;

    /** 多实例广播：本机发布，所有实例订阅后各自推给本地连接 */
    private final StringRedisTemplate stringRedisTemplate;

    public static final String BROADCAST_CHANNEL = "ws:broadcast";
    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String userId = attr(session, "userId");
        String role = attr(session, "role");
        if (userId == null || role == null) {
            closeQuietly(session);
            return;
        }
        USER_SESSIONS.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(session);
        ROLE_SESSIONS.computeIfAbsent(role, k -> ConcurrentHashMap.newKeySet()).add(session);
        // 骑手连接建立即在 Redis 打上在线标记（TTL 即离线判定窗口）
        if ("RIDER".equalsIgnoreCase(role)) {
            riderOnlineService.markOnlineByUserId(userId);
        }
        log.info("WebSocket 连接建立: userId={}, role={}, 在线连接数={}", userId, role, USER_SESSIONS.size());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        updateRiderOnlineOnClose(session);
        removeSession(session);
        log.info("WebSocket 连接关闭: sessionId={}, status={}", session.getId(), status);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        // 连接建立后 token 仍会到期：心跳与发消息前统一校验，过期就断开并让前端重新登录
        if (tokenExpired(session)) {
            sendText(session, buildPayload("TOKEN_EXPIRED", Map.of("message", "登录已过期，请重新登录")));
            closeQuietly(session);
            return;
        }
        String payload = message.getPayload();
        // 客户端心跳：回复 pong，并用心跳续期骑手在线状态
        if ("ping".equals(payload)) {
            String userId = attr(session, "userId");
            String role = attr(session, "role");
            if ("RIDER".equalsIgnoreCase(role) && userId != null) {
                riderOnlineService.markOnlineByUserId(userId);
            }
            sendText(session, "{\"type\":\"PONG\"}");
            return;
        }
        if (payload.startsWith("{")) {
            handleChatMessage(session, payload);
        }
    }

    /** 握手时记下的 token 过期时间是否已过（缺省视为未过期，兼容旧连接） */
    private boolean tokenExpired(WebSocketSession session) {
        Object expireAt = session.getAttributes().get("expireAt");
        if (!(expireAt instanceof Long millis)) {
            return false;
        }
        return System.currentTimeMillis() > millis;
    }

    /**
     * 订单聊天帧：{@code {"type":"CHAT","orderId":"...","content":"..."}}。
     *
     * <p>落库后广播给订单三方（学生、商户、骑手），发送人也会收到自己的消息，
     * 前端据此渲染回执，不需要本地先插一条再等服务器。
     */
    private void handleChatMessage(WebSocketSession session, String payload) {
        String userId = attr(session, "userId");
        String role = attr(session, "role");
        if (userId == null) {
            return;
        }
        try {
            JsonNode node = MAPPER.readTree(payload);
            if (!"CHAT".equals(node.path("type").asText())) {
                return;
            }
            String orderId = node.path("orderId").asText("");
            String content = node.path("content").asText("");
            int msgType = node.path("msgType").asInt(1);
            ChatMessage saved = chatService.send(orderId, userId, role, content, msgType);
            pushChat(orderId, saved);
        } catch (BusinessException e) {
            sendText(session, buildPayload("CHAT_ERROR", Map.of("message", e.getMessage())));
        } catch (Exception e) {
            log.warn("聊天消息处理失败: userId={}, err={}", userId, e.getMessage());
            sendText(session, buildPayload("CHAT_ERROR", Map.of("message", "消息发送失败")));
        }
    }

    /** 把一条聊天消息推给会话各方（REST 入口，如转接的系统消息） */
    public void pushChat(String roomId, ChatMessage message) {
        if (chatService.isSupportRoom(roomId)) {
            String owner = chatService.supportOwner(roomId);
            if (owner != null) {
                sendToUser(owner, "CHAT", message);
            }
            broadcastToRole("ADMIN", "CHAT", message);
        } else {
            chatService.participantList(roomId).forEach(pid -> sendToUser(pid, "CHAT", message));
            // 客服介入后也要实时收到这条订单群聊的消息（客服不在 participants 里）
            String assignee = chatService.sessionAssignee(roomId);
            if (assignee != null) {
                sendToUser(assignee, "CHAT", message);
            }
        }
    }

    /** 用户申请客服介入：群成员收一条系统提示，同时通知全体客服刷新工作台 */
    public void pushSupportRequest(String roomId, ChatMessage message) {
        if (message != null) {
            pushChat(roomId, message);
        }
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("roomId", roomId);
        broadcastToRole("ADMIN", "SUPPORT_REQUEST", data);
    }

    /** 业务事件写一条系统消息并推给会话各方（下单 / 接单 / 配送 / 送达） */
    public void systemMessage(String roomId, String content) {
        try {
            ChatMessage message = chatService.systemMessage(roomId, content);
            if (message != null) {
                pushChat(roomId, message);
            }
        } catch (Exception e) {
            log.warn("系统消息发送失败: roomId={}, err={}", roomId, e.getMessage());
        }
    }

    /** 通知会话各方：某条消息被撤回 */
    public void pushRecall(String roomId, String messageId) {
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("roomId", roomId);
        data.put("messageId", messageId);
        if (chatService.isSupportRoom(roomId)) {
            String owner = chatService.supportOwner(roomId);
            if (owner != null) {
                sendToUser(owner, "CHAT_RECALL", data);
            }
            broadcastToRole("ADMIN", "CHAT_RECALL", data);
        } else {
            chatService.participantList(roomId).forEach(pid -> sendToUser(pid, "CHAT_RECALL", data));
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("WebSocket 传输异常: sessionId={}, msg={}", session.getId(), exception.getMessage());
        updateRiderOnlineOnClose(session);
        removeSession(session);
    }

    /** 断线时清除骑手在线标记，避免「已离线仍显示在线」 */
    private void updateRiderOnlineOnClose(WebSocketSession session) {
        String userId = attr(session, "userId");
        String role = attr(session, "role");
        if ("RIDER".equalsIgnoreCase(role) && userId != null) {
            riderOnlineService.markOfflineByUserId(userId);
        }
    }

    // ------------------------------------------------------------------
    // 对外推送方法：供 order / delivery 模块调用
    // ------------------------------------------------------------------

    /** 推送给指定用户（学生、商户）：先走 Redis 广播，Redis 不可用时退化为本机直推 */
    public void sendToUser(String userId, String type, Object data) {
        String payload = buildPayload(type, data);
        if (!publish("user", userId, payload)) {
            sendLocal("user", userId, payload);
        }
    }

    /** 广播给某角色的全部在线连接（骑手订单大厅） */
    public void broadcastToRole(String role, String type, Object data) {
        String payload = buildPayload(type, data);
        if (!publish("role", role, payload)) {
            sendLocal("role", role, payload);
        }
    }

    /** 发布多实例广播消息；返回 false 时由调用方本机兜底 */
    private boolean publish(String target, String id, String payload) {
        try {
            Map<String, String> envelope = new LinkedHashMap<>();
            envelope.put("target", target);
            envelope.put("id", id);
            envelope.put("payload", payload);
            stringRedisTemplate.convertAndSend(BROADCAST_CHANNEL, MAPPER.writeValueAsString(envelope));
            return true;
        } catch (Exception e) {
            log.debug("WebSocket Redis 广播失败，降级本机推送: {}", e.getMessage());
            return false;
        }
    }

    /** 供 Redis 订阅者调用：只推本机已建立的连接 */
    public void sendLocal(String target, String id, String payload) {
        if ("role".equals(target)) {
            Set<WebSocketSession> sessions = ROLE_SESSIONS.get(id);
            if (sessions != null) {
                sessions.forEach(session -> sendText(session, payload));
            }
        } else {
            Set<WebSocketSession> sessions = USER_SESSIONS.get(id);
            if (sessions != null) {
                sessions.forEach(session -> sendText(session, payload));
            }
        }
    }

    /** 当前在线连接数（用于数据看板） */
    public int onlineCount(String role) {
        Set<WebSocketSession> sessions = ROLE_SESSIONS.get(role);
        return sessions == null ? 0 : sessions.size();
    }

    // ------------------------------------------------------------------

    private String buildPayload(String type, Object data) {
        try {
            return MAPPER.writeValueAsString(Map.of("type", type, "data", data));
        } catch (Exception e) {
            log.error("WebSocket 消息序列化失败", e);
            return "{\"type\":\"ERROR\",\"data\":null}";
        }
    }

    private void sendText(WebSocketSession session, String text) {
        try {
            if (session.isOpen()) {
                session.sendMessage(new TextMessage(text));
            }
        } catch (IOException e) {
            log.warn("WebSocket 推送失败: sessionId={}, msg={}", session.getId(), e.getMessage());
            removeSession(session);
        }
    }

    private void removeSession(WebSocketSession session) {
        String userId = attr(session, "userId");
        String role = attr(session, "role");
        if (userId != null) {
            Set<WebSocketSession> sessions = USER_SESSIONS.get(userId);
            if (sessions != null) {
                sessions.remove(session);
                if (sessions.isEmpty()) {
                    USER_SESSIONS.remove(userId);
                }
            }
        }
        if (role != null) {
            Set<WebSocketSession> sessions = ROLE_SESSIONS.get(role);
            if (sessions != null) {
                sessions.remove(session);
                if (sessions.isEmpty()) {
                    ROLE_SESSIONS.remove(role);
                }
            }
        }
    }

    private String attr(WebSocketSession session, String key) {
        Object value = session.getAttributes().get(key);
        return value == null ? null : String.valueOf(value);
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            session.close(CloseStatus.NOT_ACCEPTABLE);
        } catch (IOException ignored) {
            // 关闭失败无需处理
        }
    }
}
