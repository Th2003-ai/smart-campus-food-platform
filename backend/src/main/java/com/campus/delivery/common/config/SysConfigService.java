package com.campus.delivery.common.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code sys_config} 的统一读取与写入（带 30 秒本地缓存）。
 *
 * <p>为什么不再各模块自己写 SQL：
 * <ul>
 *   <li>之前 {@code order.auto.cancel.minutes} 由 {@code OrderTimeoutQueue} 自己查库，
 *       新增的定时任务开关又在别处各写一遍，口径容易漂移；</li>
 *   <li>配置是「读多写极少」，本地缓存 30 秒足够，同时保留 {@link #put} 的写时失效，
 *       管理端改完最多 30 秒生效，不需要重启。</li>
 * </ul>
 *
 * <p>注意：{@link com.campus.delivery.modules.cache.service.DictCacheService} 也缓存了
 * {@code sys_config} 整表，但它服务的是「演示用字典镜像」；这里保留独立的按 key 缓存，
 * 避免把字典刷新频率和业务开关耦合在一起。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SysConfigService {

    /** 配置缓存有效期：30 秒（开关类配置对时效要求不高，但也不能缓存太久） */
    private static final long CACHE_MS = 30_000L;

    private final JdbcTemplate jdbcTemplate;

    private final Map<String, CachedValue> cache = new ConcurrentHashMap<>();

    /** 读取配置值；缺失、空串或读库异常时返回默认值 */
    public String get(String key, String defaultValue) {
        if (!StringUtils.hasText(key)) {
            return defaultValue;
        }
        long now = System.currentTimeMillis();
        CachedValue cached = cache.get(key);
        if (cached != null && now - cached.at() < CACHE_MS) {
            return cached.value() == null ? defaultValue : cached.value();
        }
        String value = null;
        try {
            value = jdbcTemplate.query(
                    "SELECT config_value FROM sys_config WHERE config_key = ?",
                    rs -> rs.next() ? rs.getString(1) : null, key);
        } catch (Exception e) {
            // 读不到配置不能影响主流程：本次用默认值，但不写缓存，下次继续尝试回源
            log.warn("读取 sys_config 失败: key={}, err={}", key, e.getMessage());
            return defaultValue;
        }
        cache.put(key, new CachedValue(value, now));
        return StringUtils.hasText(value) ? value.trim() : defaultValue;
    }

    /** 读取整型配置；解析失败时用默认值 */
    public int getInt(String key, int defaultValue) {
        String raw = get(key, null);
        if (!StringUtils.hasText(raw)) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            log.warn("配置 {} 不是合法整数: {}，使用默认值 {}", key, raw, defaultValue);
            return defaultValue;
        }
    }

    /**
     * 读取布尔配置。
     *
     * <p>接受 {@code true/false}、{@code 1/0}、{@code on/off}、{@code yes/no}，
     * 其它值按默认值处理——管理端手工填错时不应该把功能意外关掉。
     */
    public boolean getBoolean(String key, boolean defaultValue) {
        String raw = get(key, null);
        if (!StringUtils.hasText(raw)) {
            return defaultValue;
        }
        String v = raw.trim().toLowerCase();
        if ("true".equals(v) || "1".equals(v) || "on".equals(v) || "yes".equals(v)) {
            return true;
        }
        if ("false".equals(v) || "0".equals(v) || "off".equals(v) || "no".equals(v)) {
            return false;
        }
        log.warn("配置 {} 不是合法布尔值: {}，使用默认值 {}", key, raw, defaultValue);
        return defaultValue;
    }

    /** 有则更新、无则插入，并立刻失效本地缓存（管理端任务开关用） */
    public void put(String key, String value, String remark) {
        if (!StringUtils.hasText(key)) {
            throw new IllegalArgumentException("配置键不能为空");
        }
        String trimmedKey = key.trim();
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_config WHERE config_key = ?", Integer.class, trimmedKey);
        if (count != null && count > 0) {
            jdbcTemplate.update("UPDATE sys_config SET config_value = ?, remark = ? WHERE config_key = ?",
                    value, remark, trimmedKey);
        } else {
            jdbcTemplate.update(
                    "INSERT INTO sys_config (id, config_key, config_value, remark) VALUES (?, ?, ?, ?)",
                    UUID.randomUUID().toString().replace("-", ""), trimmedKey, value, remark);
        }
        cache.remove(trimmedKey);
    }

    /** 手动失效单个 key（写操作之外，配置变更回调也可调用） */
    public void invalidate(String key) {
        cache.remove(key);
    }

    /** 全量失效：字典刷新、批量导入后调用 */
    public void invalidateAll() {
        cache.clear();
    }

    /** 当前缓存快照（运维查看用，不含敏感值） */
    public Map<String, String> snapshot() {
        Map<String, String> result = new LinkedHashMap<>();
        cache.forEach((key, value) -> result.put(key, value.value()));
        return result;
    }

    private record CachedValue(String value, long at) {
    }
}