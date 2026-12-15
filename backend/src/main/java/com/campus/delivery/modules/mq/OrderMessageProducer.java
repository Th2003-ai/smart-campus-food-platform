package com.campus.delivery.modules.mq;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 订单消息生产者：下单成功后把订单消息投递到交换机。
 *
 * <p>发送动作很快，调用方不需要等待后续业务处理，真正的处理交给消费者异步完成，
 * 这就是消息队列削峰、异步的价值。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderMessageProducer {

    private final RabbitTemplate rabbitTemplate;

    /** 本机没起 RabbitMQ 时保持 false：直接跳过发送，避免每次下单都尝试连接 5672 */
    @Value("${campus.mq.rabbit.enabled:false}")
    private boolean enabled;

    /**
     * 发送订单创建消息。
     *
     * @param message 订单消息
     */
    public void sendOrderCreate(OrderMessage message) {
        if (!enabled) {
            return;
        }
        // Publisher Confirm：Broker 确认后 if 失败只记日志，订单已落库不阻断下单
        CorrelationData correlation = new CorrelationData(message.getOrderId());
        correlation.getFuture().whenComplete((confirm, ex) -> {
            if (ex != null) {
                log.warn("【MQ生产者】消息确认异常: orderId={}, err={}",
                        message.getOrderId(), ex.getMessage());
            } else if (confirm != null && !confirm.isAck()) {
                log.warn("【MQ生产者】Broker 未确认消息: orderId={}, reason={}",
                        message.getOrderId(), confirm.getReason());
            }
        });
        rabbitTemplate.convertAndSend(
                MqConstants.ORDER_EXCHANGE,
                MqConstants.ORDER_CREATE_ROUTING_KEY,
                message,
                correlation);
        log.info("【MQ生产者】订单消息已投递: orderNo={}, orderId={}",
                message.getOrderNo(), message.getOrderId());
    }
}
