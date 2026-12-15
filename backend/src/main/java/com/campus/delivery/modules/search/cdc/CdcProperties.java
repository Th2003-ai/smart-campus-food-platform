package com.campus.delivery.modules.search.cdc;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** CDC 配置：MySQL binlog → Debezium → Kafka → ES */
@Data
@Component
@ConfigurationProperties(prefix = "campus.cdc")
public class CdcProperties {

    /** 总开关；ES 没开时也可以单独关 CDC */
    private boolean enabled = true;

    private String host = "localhost";

    private int port = 3306;

    private String database = "campus_ai_delivery";

    /** 需要 REPLICATION SLAVE / REPLICATION CLIENT 权限的账号 */
    private String user = "cdc";

    private String password = "Cdc@Campus2026";

    /** Debezium 要求唯一，避免和已有 slave 冲突 */
    private long serverId = 184054;

    /** Kafka topic；viaKafka=false 时直接写 ES */
    private String topic = "campus.cdc";

    /** true：事件先发 Kafka，再由消费者写 ES；false：进程内直接写 ES */
    private boolean viaKafka = true;
}
