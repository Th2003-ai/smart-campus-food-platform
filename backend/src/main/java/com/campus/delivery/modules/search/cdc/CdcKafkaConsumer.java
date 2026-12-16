package com.campus.delivery.modules.search.cdc;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Kafka 消费者：把 CDC 事件写进 ES */
@Slf4j
@Component
@EnableKafka
@RequiredArgsConstructor
public class CdcKafkaConsumer {

    private final ObjectMapper objectMapper;
    private final CdcIndexService cdcIndexService;

    @KafkaListener(
            topics = "${campus.cdc.topic:campus.cdc}",
            groupId = "campus-cdc-es",
            autoStartup = "${campus.mq.kafka.enabled:false}")
    public void onMessage(String message) {
        try {
            CdcEvent event = objectMapper.readValue(message, CdcEvent.class);
            cdcIndexService.apply(event);
        } catch (Exception e) {
            log.warn("CDC 消费失败: {}", e.getMessage());
        }
    }
}
