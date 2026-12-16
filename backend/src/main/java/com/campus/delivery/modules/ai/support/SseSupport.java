package com.campus.delivery.modules.ai.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/**
 * AI 流式输出的小工具：统一 SSE 事件的发送与异常吞掉。
 *
 * <p>为什么要吞异常：SSE 的 {@code send()} 在浏览器已经断开时会抛 IOException，
 * 此时再往外抛只会打断业务收尾（比如落 Redis、建工单），所以这里 log 一下继续。
 */
@Slf4j
public final class SseSupport {

    private SseSupport() {
    }

    /** 发送一段增量文本；返回 false 表示发送失败（客户端多半已断开） */
    public static boolean delta(SseEmitter emitter, String text) {
        if (text == null || text.isEmpty()) {
            return true;
        }
        return send(emitter, "delta", Map.of("text", text));
    }

    /**
     * 发送任意命名事件（data 会被序列化为 JSON）。
     *
     * @return true 发送成功；false 发送失败（客户端断开 / 连接已关闭）
     */
    public static boolean send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
            return true;
        } catch (Exception e) {
            log.debug("SSE 发送失败（客户端可能已断开）: event={}, msg={}", event, e.getMessage());
            return false;
        }
    }

    public static void error(SseEmitter emitter, String message) {
        send(emitter, "error", Map.of("message", message == null ? "AI 服务异常" : message));
    }

    public static void complete(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception e) {
            log.debug("SSE 关闭失败: {}", e.getMessage());
        }
    }

    public static void completeWithError(SseEmitter emitter, Throwable error) {
        try {
            emitter.completeWithError(error);
        } catch (Exception e) {
            log.debug("SSE 异常关闭失败: {}", e.getMessage());
        }
    }
}
