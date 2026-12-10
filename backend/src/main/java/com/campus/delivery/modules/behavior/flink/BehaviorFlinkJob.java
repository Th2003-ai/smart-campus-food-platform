package com.campus.delivery.modules.behavior.flink;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.functions.MapFunction;
import org.apache.flink.api.java.tuple.Tuple2;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.datastream.SingleOutputStreamOperator;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.functions.sink.RichSinkFunction;
import org.apache.flink.streaming.api.windowing.assigners.TumblingProcessingTimeWindows;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.streaming.api.windowing.time.Time;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Flink 实时热度作业：Kafka {@code t.behavior} -> 30 秒滚动窗口按菜品计数 -> Redis ZSet。
 *
 * <p>独立进程启动（不进 Spring 容器），因为 Flink 自带 JobManager/TaskManager 生命周期，
 * 塞进 Web 容器里既难排查又抢线程池。依赖以 provided 引入，所以本类不出现在 fat jar。
 *
 * <pre>
 *   java --add-opens java.base/java.util=ALL-UNNAMED \
 *        --add-opens java.base/java.lang=ALL-UNNAMED \
 *        -cp "target/classes;$(mvn -q exec:exec ...)" \
 *        com.campus.delivery.modules.behavior.flink.BehaviorFlinkJob
 * </pre>
 *
 * <p>参数：args[0]=kafka bootstrap（默认 localhost:9092），args[1]=redis host（默认 localhost）。
 */
public final class BehaviorFlinkJob {

    private static final Logger LOG = LoggerFactory.getLogger(BehaviorFlinkJob.class);

    /** Flink 窗口结果写入的 ZSet，与 BehaviorService.FLINK_HOT_KEY 保持一致 */
    private static final String FLINK_HOT_KEY = "cache:dish:hot:flink";

    private BehaviorFlinkJob() {
    }

    public static void main(String[] args) throws Exception {
        String bootstrap = args.length > 0 ? args[0] : "localhost:9092";
        String redisHost = args.length > 1 ? args[1] : "localhost";
        int redisPort = args.length > 2 ? Integer.parseInt(args[2]) : 6379;

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setParallelism(2);

        KafkaSource<String> source = KafkaSource.<String>builder()
                .setBootstrapServers(bootstrap)
                .setTopics("t.behavior")
                .setGroupId("g.behavior.flink")
                .setStartingOffsets(OffsetsInitializer.latest())
                .setValueOnlyDeserializer(new SimpleStringSchema())
                .build();

        DataStream<String> behaviors =
                env.fromSource(source, WatermarkStrategy.noWatermarks(), "kafka-behavior");

        SingleOutputStreamOperator<Tuple2<String, Integer>> windowed = behaviors
                .map(new JsonToDish())
                .returns(Types.TUPLE(Types.STRING, Types.INT))
                .filter(t -> t != null && t.f0 != null && !t.f0.isBlank())
                .keyBy(t -> t.f0)
                .window(TumblingProcessingTimeWindows.of(Time.seconds(30)))
                .reduce((a, b) -> Tuple2.of(a.f0, a.f1 + b.f1))
                .returns(Types.TUPLE(Types.STRING, Types.INT));

        windowed.addSink(new RedisHotSink(redisHost, redisPort)).name("redis-flink-hot");

        env.execute("campus-behavior-hot");
    }

    /** 从行为消息里取 dishId：{ "dishId": "...", "action": "VIEW", ... } */
    static final class JsonToDish implements MapFunction<String, Tuple2<String, Integer>> {

        private static final ObjectMapper MAPPER = new ObjectMapper();

        @Override
        public Tuple2<String, Integer> map(String raw) {
            try {
                JsonNode node = MAPPER.readTree(raw);
                String dishId = node.path("dishId").asText("");
                if (dishId.isBlank()) {
                    return null;
                }
                return Tuple2.of(dishId, 1);
            } catch (Exception e) {
                LOG.warn("丢弃无法解析的行为消息: {}", raw);
                return null;
            }
        }
    }

    /** 每个 30 秒窗口的计数累加进 Redis ZSet，代表该菜品「累计实时热度」 */
    static final class RedisHotSink extends RichSinkFunction<Tuple2<String, Integer>> {

        private final String host;
        private final int port;
        private transient RedisClient client;
        private transient StatefulRedisConnection<String, String> connection;

        RedisHotSink(String host, int port) {
            this.host = host;
            this.port = port;
        }

        @Override
        public void open(org.apache.flink.configuration.Configuration parameters) {
            client = RedisClient.create("redis://" + host + ":" + port);
            connection = client.connect();
            LOG.info("Flink 热度 Sink 已连接 Redis {}:{}", host, port);
        }

        @Override
        public void invoke(Tuple2<String, Integer> value, Context context) {
            RedisCommands<String, String> commands = connection.sync();
            Double score = commands.zincrby(FLINK_HOT_KEY, value.f1, value.f0);
            LOG.info("Flink 30s 窗口: dishId={} 本窗口行为 {} 次，累计热度 {}",
                    value.f0, value.f1, score == null ? 0 : score.longValue());
        }

        @Override
        public void close() {
            if (connection != null) {
                connection.close();
            }
            if (client != null) {
                client.shutdown();
            }
        }
    }
}
