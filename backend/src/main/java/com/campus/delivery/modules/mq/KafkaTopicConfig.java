package com.campus.delivery.modules.mq;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Kafka topic 声明。
 *
 * <p>3 个分区、副本数 1（单机演示）：分区数决定同一消费组内的并行度，
 * 消息按 key（orderId）哈希落到固定分区，因此「同一订单的消息顺序」是有保证的。
 * 真实集群把副本数调到 3，并设置 min.insync.replicas=2。
 */
@Configuration
@ConditionalOnProperty(prefix = "campus.mq.kafka", name = "enabled", havingValue = "true")
public class KafkaTopicConfig {

    @Bean
    public NewTopic orderCreateTopic() {
        return TopicBuilder.name(MqConstants.ORDER_CREATE_TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }

    /** 行为 topic：Flink 侧按 dishId 分组统计，分区数与订单 topic 保持一致 */
    @Bean
    public NewTopic behaviorTopic() {
        return TopicBuilder.name(MqConstants.BEHAVIOR_TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }

    /** 全文检索 CDC topic：按业务主键分区，同一条文档的 binlog 事件保持有序 */
    @Bean
    public NewTopic cdcTopic() {
        return TopicBuilder.name(MqConstants.CDC_TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }

    /** CDC 死信 topic：消费重试耗尽或消息格式错误时保留原始报文 */
    @Bean
    public NewTopic cdcDeadLetterTopic() {
        return TopicBuilder.name(MqConstants.CDC_DLT_TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }
}
