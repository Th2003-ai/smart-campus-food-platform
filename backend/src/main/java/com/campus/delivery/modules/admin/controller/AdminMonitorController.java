package com.campus.delivery.modules.admin.controller;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.security.RequiresRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * 运维看板：把「缓存到底在不在工作」变成看得见的数字。
 *
 * <p>三块数据都只读、都取自运行时：
 * <ul>
 *   <li>缓存命中率 = Redis {@code INFO stats} 的 keyspace_hits / (hits + misses)；</li>
 *   <li>打库次数 = MySQL {@code Com_select}（演示时前后各读一次就是「本次打了多少次库」）；</li>
 *   <li>热榜来源 = {@code cache:dish:hot}（ZSet），抢单时间线 = {@code grab_log}。</li>
 * </ul>
 */
@Tag(name = "23-运维看板", description = "缓存命中率、打库次数、热榜与抢单时间线")
@RestController
@RequestMapping("/admin/monitor")
@RequiredArgsConstructor
@RequiresRole("ADMIN")
public class AdminMonitorController {

    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbcTemplate;

    @Operation(summary = "看板总览", description = "缓存命中率 + 打库次数 + 热榜 TopN + 抢单时间线，前端 3 秒轮询")
    @GetMapping("/overview")
    public Result<Map<String, Object>> overview(@RequestParam(defaultValue = "8") int topN) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cache", cacheStats());
        result.put("hot", hotDishes(Math.min(Math.max(topN, 1), 20)));
        result.put("grab", recentGrabs(10));
        return Result.ok(result);
    }

    /** Redis 命中率 / 键数量 / 内存 */
    private Map<String, Object> cacheStats() {
        Map<String, Object> cache = new LinkedHashMap<>();
        long hits = 0;
        long misses = 0;
        long dbsize = 0;
        long usedMemory = 0;
        long connected = 0;
        boolean up = true;
        try (RedisConnection conn = Objects.requireNonNull(redis.getConnectionFactory()).getConnection()) {
            Properties stats = conn.serverCommands().info("stats");
            Properties memory = conn.serverCommands().info("memory");
            Properties clients = conn.serverCommands().info("clients");
            hits = parseLong(stats, "keyspace_hits");
            misses = parseLong(stats, "keyspace_misses");
            dbsize = conn.serverCommands().dbSize();
            usedMemory = parseLong(memory, "used_memory");
            connected = parseLong(clients, "connected_clients");
        } catch (Exception e) {
            up = false;
        }
        long total = hits + misses;
        cache.put("up", up);
        cache.put("hits", hits);
        cache.put("misses", misses);
        cache.put("hitRate", total == 0 ? null : Math.round(hits * 1000.0 / total) / 10.0);
        cache.put("keys", dbsize);
        cache.put("usedMemoryKb", Math.round(usedMemory / 1024.0));
        cache.put("clients", connected);
        cache.put("comSelect", comSelect());
        return cache;
    }

    /** MySQL 累计 SELECT 次数：演示时前后相减 = 这一段请求打了多少次库 */
    private long comSelect() {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList("SHOW GLOBAL STATUS LIKE 'Com_select'");
            if (rows.isEmpty()) {
                return 0L;
            }
            Object value = rows.get(0).get("Value");
            return value == null ? 0L : Long.parseLong(value.toString());
        } catch (Exception e) {
            return 0L;
        }
    }

    /** 热榜：ZSet 的 score 就是近 24h 下单次数 */
    private List<Map<String, Object>> hotDishes(int topN) {
        List<Map<String, Object>> list = new ArrayList<>();
        Set<ZSetOperations.TypedTuple<String>> tuples =
                redis.opsForZSet().reverseRangeWithScores(RedisKeys.HOT_DISH, 0, topN - 1L);
        if (tuples == null || tuples.isEmpty()) {
            return list;
        }
        List<String> ids = new ArrayList<>();
        for (ZSetOperations.TypedTuple<String> tuple : tuples) {
            ids.add(cleanId(tuple.getValue()));
        }
        Map<String, String> names = dishNames(ids);
        for (ZSetOperations.TypedTuple<String> tuple : tuples) {
            Map<String, Object> row = new LinkedHashMap<>();
            String id = cleanId(tuple.getValue());
            row.put("dishId", id);
            row.put("dishName", names.getOrDefault(id, "菜品" + id));
            row.put("score", tuple.getScore() == null ? 0 : tuple.getScore().longValue());
            list.add(row);
        }
        return list;
    }

    /** 榜单成员是 JSON 序列化过的字符串（带引号），这里去掉首尾引号 */
    private String cleanId(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\"", "");
    }

    private Map<String, String> dishNames(List<String> ids) {
        Map<String, String> names = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return names;
        }
        String in = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        jdbcTemplate.query("SELECT id, dish_name FROM dish WHERE id IN (" + in + ")",
                rs -> {
                    names.put(rs.getString("id"), rs.getString("dish_name"));
                }, ids.toArray());
        return names;
    }

    /** 抢单时间线：一成一败最能说明乐观锁 */
    private List<Map<String, Object>> recentGrabs(int limit) {
        try {
            return jdbcTemplate.queryForList(
                    "SELECT o.order_no AS orderNo, g.rider_id AS riderId, g.result AS result, "
                            + "g.fail_reason AS failReason, DATE_FORMAT(g.create_time, '%H:%i:%s') AS time "
                            + "FROM grab_log g LEFT JOIN orders o ON o.id = g.order_id "
                            + "ORDER BY g.create_time DESC, g.id DESC LIMIT ?", limit);
        } catch (Exception e) {
            return List.of();
        }
    }

    private long parseLong(Properties props, String key) {
        if (props == null) {
            return 0L;
        }
        Object value = props.get(key);
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(value.toString().trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}