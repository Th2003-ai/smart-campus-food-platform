package com.campus.delivery.modules.search.cdc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.debezium.engine.ChangeEvent;
import io.debezium.engine.DebeziumEngine;
import io.debezium.engine.format.Json;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * MySQL binlog CDC（方案三）：
 *
 * <pre>
 * MySQL binlog → Debezium Engine → Kafka(campus.cdc) → CdcKafkaConsumer → ES
 *                              ↘ Kafka 不可用时直接写 ES（兜底）
 * </pre>
 *
 * <p>只监听 dish / shop / knowledge_base 三张表；事件只带主键，
 * 消费者按主键回表写 ES，保证 ES 数据与数据库一致。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MysqlCdcService {

    private final CdcProperties properties;
    private final ObjectMapper objectMapper;
    private final KafkaTemplate<String, String> kafkaTemplate;

    /** Kafka 总开关：未开启时即使 CDC 配了 via-kafka 也不发消息，避免连接 9092 刷告警 */
    @Value("${campus.mq.kafka.enabled:false}")
    private boolean kafkaEnabled;
    private final CdcIndexService cdcIndexService;

    private DebeziumEngine<ChangeEvent<String, String>> engine;
    private ExecutorService executor;

    @PostConstruct
    public void start() {
        if (!properties.isEnabled()) {
            log.info("CDC 未启用（campus.cdc.enabled=false）");
            return;
        }
        try {
            Files.createDirectories(Path.of("data"));
            Properties props = buildProperties();
            engine = DebeziumEngine.create(Json.class)
                    .using(props)
                    .notifying(this::onChange)
                    .build();
            executor = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "debezium-cdc");
                thread.setDaemon(true);
                return thread;
            });
            executor.execute(engine);
            log.info("CDC 已启动: {}:{}/{} → Kafka topic={}（viaKafka={}）",
                    properties.getHost(), properties.getPort(), properties.getDatabase(),
                    properties.getTopic(), properties.isViaKafka());
        } catch (Exception e) {
            log.error("CDC 启动失败（不影响应用，可继续用定时同步）: {}", e.getMessage(), e);
        }
    }

    private Properties buildProperties() {
        Properties props = new Properties();
        props.setProperty("connector.class", "io.debezium.connector.mysql.MySqlConnector");
        props.setProperty("name", "campus-cdc");
        props.setProperty("database.hostname", properties.getHost());
        props.setProperty("database.port", String.valueOf(properties.getPort()));
        props.setProperty("database.user", properties.getUser());
        props.setProperty("database.password", properties.getPassword());
        props.setProperty("database.server.id", String.valueOf(properties.getServerId()));
        props.setProperty("topic.prefix", "campus");
        props.setProperty("database.include.list", properties.getDatabase());
        props.setProperty("table.include.list",
                properties.getDatabase() + ".dish,"
                        + properties.getDatabase() + ".shop,"
                        + properties.getDatabase() + ".knowledge_base");
        // 文件式 offset / schema history：单机演示无需 Kafka Connect
        props.setProperty("offset.storage", "org.apache.kafka.connect.storage.FileOffsetBackingStore");
        props.setProperty("offset.storage.file.filename", "data/cdc-offsets.dat");
        props.setProperty("offset.flush.interval.ms", "1000");
        props.setProperty("schema.history.internal",
                "io.debezium.storage.file.history.FileSchemaHistory");
        props.setProperty("schema.history.internal.file.filename", "data/cdc-schema-history.dat");
        props.setProperty("include.schema.changes", "false");
        props.setProperty("tombstones.on.delete", "false");
        props.setProperty("database.ssl.mode", "disabled");
        // MySQL 8 + Connector/J 8 使用 caching_sha2/公钥认证时需要显式允许公钥检索
        props.setProperty("database.allowPublicKeyRetrieval", "true");
        // MySQL 8 服务器默认时区可能是 UTC/中国标准时间，显式指定避免 Unrecognized time zone
        props.setProperty("database.connectionTimeZone", "Asia/Shanghai");
        props.setProperty("snapshot.mode", "initial");
        return props;
    }

    /** Debezium 回调：解析出 table/op/id，发 Kafka 或直接写 ES */
    private void onChange(ChangeEvent<String, String> event) {
        String value = event.value();
        if (value == null || value.isBlank()) {
            return;
        }
        try {
            log.debug("CDC raw value: {}", value.length() > 300 ? value.substring(0, 300) : value);
            JsonNode root = objectMapper.readTree(value);
            // Debezium JSON 默认是 {"schema":..., "payload":{...}} 信封
            JsonNode payloadNode = root.has("payload") ? root.path("payload") : root;
            JsonNode source = payloadNode.path("source");
            String table = source.path("table").asText();
            String op = payloadNode.path("op").asText();
            // 条件只决定字段名，path() 调用只写一次（Sonar S9358）
            JsonNode row = payloadNode.path("d".equals(op) ? "before" : "after");
            String id = row.path("id").asText();
            if (!"r".equals(op)) {
                log.info("CDC 收到 binlog: table={}, op={}, id={}", table, op, id);
            }
            if (id == null || id.isBlank()) {
                return;
            }
            CdcEvent cdcEvent = new CdcEvent(table, op, id);
            boolean viaKafka = kafkaEnabled && properties.isViaKafka();
            if (viaKafka) {
                // 主链路：Kafka 发送成功则交给 CdcKafkaConsumer 写 ES；
                // 发送失败立即降级为进程内直写，保证 Kafka 故障时搜索仍可更新。
                if (!sendToKafka(id, cdcEvent)) {
                    log.warn("CDC 发 Kafka 失败，降级直写 ES: table={}, op={}, id={}", table, op, id);
                    cdcIndexService.apply(cdcEvent);
                }
            } else {
                cdcIndexService.apply(cdcEvent);
            }
            if (!"r".equals(op)) {
                log.info("CDC 实时同步: table={}, op={}, id={}, viaKafka={}", table, op, id, viaKafka);
            }
        } catch (Exception e) {
            log.warn("CDC 事件解析失败: {}", e.getMessage());
        }
    }

    /** 投递 Kafka；返回是否成功，失败时由调用方直写 ES 兜底。 */
    private boolean sendToKafka(String id, CdcEvent cdcEvent) {
        try {
            String payload = objectMapper.writeValueAsString(cdcEvent);
            kafkaTemplate.send(properties.getTopic(), id, payload)
                    .get(2, TimeUnit.SECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("CDC 发 Kafka 被中断");
            return false;
        } catch (Exception e) {
            log.warn("CDC 发 Kafka 失败: {}", e.getMessage());
            return false;
        }
    }

    @PreDestroy
    public void stop() {
        if (engine != null) {
            try {
                engine.close();
            } catch (IOException e) {
                log.debug("关闭 Debezium Engine 失败: {}", e.getMessage());
            }
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }
}
