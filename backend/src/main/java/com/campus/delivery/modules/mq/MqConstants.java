package com.campus.delivery.modules.mq;

/**
 * RabbitMQ 队列、交换机、路由键常量。
 *
 * <p>统一管理名字，生产者和消费者引用同一常量，避免两边字符串写错对不上。
 */
public final class MqConstants {

    private MqConstants() {
    }

    /** 订单创建队列 */
    public static final String ORDER_CREATE_QUEUE = "q.order.create";

    /** 订单直连交换机 */
    public static final String ORDER_EXCHANGE = "ex.order";

    /** 订单创建路由键 */
    public static final String ORDER_CREATE_ROUTING_KEY = "rk.order.create";

    /** 死信交换机 / 死信队列 / 死信路由键：消费失败的消息进入这里人工排查，不再无限重试 */
    public static final String ORDER_DLX_EXCHANGE = "ex.order.dlx";
    public static final String ORDER_DLQ = "q.order.dlq";
    public static final String ORDER_DLQ_ROUTING_KEY = "rk.order.dlq";

    // ===== Kafka：与上面的队列/交换机并行的一套命名 =====

    /** 订单创建 topic（3 分区，按 orderId 哈希分区） */
    public static final String ORDER_CREATE_TOPIC = "t.order.create";

    /** 订单消费组（同一组内多实例会分摊分区，实现并行消费） */
    public static final String ORDER_CREATE_GROUP = "g.order.create";

    /** 用户行为 topic（按 dishId 哈希分区，供 Flink 实时热度统计） */
    public static final String BEHAVIOR_TOPIC = "t.behavior";

    /** 全文检索 CDC topic（按业务主键哈希分区，保证同一文档事件有序） */
    public static final String CDC_TOPIC = "campus.cdc";

    /** CDC 消费重试耗尽后的死信 topic，人工排查后可回放 */
    public static final String CDC_DLT_TOPIC = "campus.cdc.dlt";

    /** CDC 消费组，多实例部署时同一分区只被一个实例消费 */
    public static final String CDC_GROUP = "campus-cdc-es";
}
