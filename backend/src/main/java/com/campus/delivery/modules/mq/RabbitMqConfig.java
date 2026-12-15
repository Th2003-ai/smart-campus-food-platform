package com.campus.delivery.modules.mq;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;

/**
 * RabbitMQ 配置：声明订单队列、直连交换机、绑定关系，并启用 JSON 消息转换。
 *
 * <p>队列和交换机都声明为持久化（durable），Broker 重启后队列仍在。
 * 消息以 JSON 传输，管理界面里能直接看到可读内容，方便演示排查。
 */
@Configuration
@ConditionalOnProperty(prefix = "campus.mq.rabbit", name = "enabled", havingValue = "true")
public class RabbitMqConfig {

    /** 订单创建队列（持久化；消费失败 nack 后进入死信队列） */
    @Bean
    public Queue orderCreateQueue() {
        Map<String, Object> args = new HashMap<>();
        args.put("x-dead-letter-exchange", MqConstants.ORDER_DLX_EXCHANGE);
        args.put("x-dead-letter-routing-key", MqConstants.ORDER_DLQ_ROUTING_KEY);
        return new Queue(MqConstants.ORDER_CREATE_QUEUE, true, false, false, args);
    }

    /** 死信交换机 */
    @Bean
    public DirectExchange orderDlxExchange() {
        return new DirectExchange(MqConstants.ORDER_DLX_EXCHANGE, true, false);
    }

    /** 死信队列：消费失败消息留档 */
    @Bean
    public Queue orderDlq() {
        return new Queue(MqConstants.ORDER_DLQ, true);
    }

    /** 死信队列绑定 */
    @Bean
    public Binding orderDlqBinding(Queue orderDlq, DirectExchange orderDlxExchange) {
        return BindingBuilder.bind(orderDlq).to(orderDlxExchange)
                .with(MqConstants.ORDER_DLQ_ROUTING_KEY);
    }

    /** 订单直连交换机（持久化） */
    @Bean
    public DirectExchange orderExchange() {
        return new DirectExchange(MqConstants.ORDER_EXCHANGE, true, false);
    }

    /** 绑定：队列通过路由键绑定到交换机 */
    @Bean
    public Binding orderCreateBinding(Queue orderCreateQueue, DirectExchange orderExchange) {
        return BindingBuilder.bind(orderCreateQueue)
                .to(orderExchange)
                .with(MqConstants.ORDER_CREATE_ROUTING_KEY);
    }

    /** 消息体用 JSON 序列化/反序列化 */
    @Bean
    public MessageConverter messageConverter() {
        return new Jackson2JsonMessageConverter();
    }
}
