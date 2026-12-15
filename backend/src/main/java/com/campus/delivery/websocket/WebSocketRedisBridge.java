package com.campus.delivery.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Redis 订阅者：接收其它实例发布的广播，只推给本机 WebSocket 连接。
 *
 * <p>这样 Nginx 把 A 用户的连接落在实例 1、消息从实例 2 发出时，实例 2 发布到
 * {@code ws:broadcast}，实例 1 订阅到后仍能推给 A 用户，解决「双实例推送不到」的问题。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebSocketRedisBridge implements MessageListener {

    private final OrderNotifyHandler orderNotifyHandler;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            JsonNode node = objectMapper.readTree(body);
            String target = node.path("target").asText();
            String id = node.path("id").asText();
            String payload = node.path("payload").asText();
            if (!id.isBlank() && !payload.isBlank()) {
                orderNotifyHandler.sendLocal(target, id, payload);
            }
        } catch (Exception e) {
            log.warn("WebSocket Redis 广播消息解析失败: {}", e.getMessage());
        }
    }
}
