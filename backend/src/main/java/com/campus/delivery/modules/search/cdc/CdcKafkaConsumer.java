package com.campus.delivery.modules.search.cdc;

import com.campus.delivery.modules.mq.MqConstants;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Kafka 消费者：把 CDC 事件写进 ES。
 *
 * <p>可靠性设计：
 * <ul>
 *   <li>消息按业务主键分区，同一文档的增删改保持局部有序；</li>
 *   <li>消费成功后才手动 ACK，失败会重试；重试耗尽写入 {@code campus.cdc.dlt}；</li>
 *   <li>{@link CdcIndexService} 按主键回查数据库再写 ES，天然幂等，重复消费不会产生脏数据；</li>
 *   <li>ES 故障时不会丢事件：未 ACK 的消息会被重新投递，或进入死信等待回放。</li>
 * </ul>
 */
@Slf4j
@Component
@EnableKafka
@RequiredArgsConstructor
public class CdcKafkaConsumer {

    private static final int MAX_APPLY_ATTEMPTS = 3;
    private static final long DLT_SEND_TIMEOUT_SECONDS = 3;

    private final ObjectMapper objectMapper;
    private final CdcIndexService cdcIndexService;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @KafkaListener(
            topics = "${campus.cdc.topic:campus.cdc}",
            groupId = MqConstants.CDC_GROUP,
            autoStartup = "${campus.mq.kafka.enabled:false}",
            concurrency = "3")
    public void onMessage(String message, Acknowledgment ack) {
        CdcEvent event;
        try {
            event = objectMapper.readValue(message, CdcEvent.class);
        } catch (Exception e) {
            // 格式错误重试没有意义，直接进入死信，保留原始报文供排查
            log.error("CDC 消息反序列化失败，投递死信: {}", e.getMessage());
            sendToDlt("unknown", message);
            ack.acknowledge();
            return;
        }

        Exception lastError = null;
        for (int attempt = 1; attempt <= MAX_APPLY_ATTEMPTS; attempt++) {
            try {
                cdcIndexService.apply(event);
                ack.acknowledge();
                log.debug("CDC 消费完成: table={}, op={}, id={}, attempt={}",
                        event.getTable(), event.getOp(), event.getId(), attempt);
                return;
            } catch (Exception e) {
                lastError = e;
                log.warn("CDC 写 ES 失败: table={}, op={}, id={}, attempt={}, err={}",
                        event.getTable(), event.getOp(), event.getId(), attempt, e.getMessage());
                if (attempt < MAX_APPLY_ATTEMPTS) {
                    sleepBackoff(attempt);
                }
            }
        }

        // 重试耗尽：写入死信并确认 offset，避免同一坏消息无限阻塞分区
        try {
            sendToDlt(event.getId(), message);
            ack.acknowledge();
            log.error("CDC 消费重试耗尽，已进入死信 topic={}: table={}, op={}, id={}, err={}",
                    MqConstants.CDC_DLT_TOPIC, event.getTable(), event.getOp(), event.getId(),
                    lastError == null ? "unknown" : lastError.getMessage());
        } catch (Exception dltError) {
            // 死信也写失败时不 ACK，让 Kafka 重新投递
            log.error("CDC 死信投递失败，不提交 offset: id={}, err={}",
                    event.getId(), dltError.getMessage());
            throw new RuntimeException("CDC 死信投递失败", dltError);
        }
    }

    private void sendToDlt(String key, String message) {
        try {
            kafkaTemplate.send(MqConstants.CDC_DLT_TOPIC, key, message)
                    .get(DLT_SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("CDC 死信投递被中断", e);
        } catch (Exception e) {
            throw new RuntimeException("CDC 死信投递失败: " + e.getMessage(), e);
        }
    }

    private void sleepBackoff(int attempt) {
        try {
            Thread.sleep(300L * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
