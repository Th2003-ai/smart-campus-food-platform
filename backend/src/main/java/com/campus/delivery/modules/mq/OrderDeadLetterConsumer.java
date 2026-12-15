package com.campus.delivery.modules.mq;

import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

/**
 * 死信队列消费者：处理失败的消息落在这里，人工排查后可重放。
 * 避免异常消息在主队列无限重试导致堆积。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "campus.mq.rabbit", name = "enabled", havingValue = "true")
public class OrderDeadLetterConsumer {

    @RabbitListener(queues = MqConstants.ORDER_DLQ)
    public void onDeadLetter(@Payload OrderMessage message,
                             Channel channel,
                             @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws Exception {
        log.error("【MQ死信】订单消息处理失败，进入死信队列: orderId={}, orderNo={}",
                message.getOrderId(), message.getOrderNo());
        channel.basicAck(deliveryTag, false);
    }
}
