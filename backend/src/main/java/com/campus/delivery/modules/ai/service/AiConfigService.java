package com.campus.delivery.modules.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.config.LlmProperties;
import com.campus.delivery.modules.ai.dto.AiConfigRequest;
import com.campus.delivery.modules.ai.entity.AiConfig;
import com.campus.delivery.modules.ai.mapper.AiConfigMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 大模型运行时配置：数据库优先，yml 兜底，带 60 秒缓存。
 *
 * <p>解决的两个问题：
 * <ol>
 *   <li>{@code ai_config} 表建了却没人用，换模型 / 换 Key 必须改配置重启；</li>
 *   <li>Key 一旦失效，只能靠改环境变量重新部署，演示现场来不及。</li>
 * </ol>
 *
 * <p>安全：返回值一律掩码；{@link #save} 时 {@code apiKey} 留空表示保持原值，
 * 避免管理端在不知道原 Key 的情况下把它清空。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiConfigService {

    /** 配置缓存 60 秒：管理端保存后最多 1 分钟生效，无需重启 */
    private static final long CACHE_MS = 60_000L;

    private final AiConfigMapper aiConfigMapper;
    private final LlmProperties properties;

    private volatile Effective cached;
    private volatile long cachedAt;

    /**
     * 生效中的模型配置。
     *
     * @param provider    服务商标识
     * @param apiUrl      接口地址
     * @param apiKey      Key（只在服务端流转）
     * @param model       模型名
     * @param temperature 温度
     * @param maxTokens   最大输出 Token
     * @param timeoutMs   非流式读超时（毫秒）
     * @param enabled     是否启用
     * @param source      配置来源：DB / YAML
     * @param updatedAt   数据库配置的更新时间（YAML 来源时为 null）
     */
    public record Effective(String provider, String apiUrl, String apiKey, String model,
                            double temperature, int maxTokens, int timeoutMs,
                            boolean enabled, String source, LocalDateTime updatedAt) {
    }

    /** 读取生效配置（带缓存） */
    public Effective effective() {
        long now = System.currentTimeMillis();
        Effective snapshot = cached;
        if (snapshot != null && now - cachedAt < CACHE_MS) {
            return snapshot;
        }
        Effective loaded = load();
        cached = loaded;
        cachedAt = now;
        return loaded;
    }

    /** 模型能力是否可用（启用 + 有地址 + 有 Key） */
    public boolean available() {
        Effective e = effective();
        return e.enabled() && StringUtils.hasText(e.apiUrl()) && StringUtils.hasText(e.apiKey());
    }

    /** 管理端展示用：Key 掩码，永远不返回原文 */
    public Map<String, Object> masked() {
        Effective e = effective();
        AiConfig row = defaultRowQuietly();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("provider", e.provider());
        map.put("apiUrl", e.apiUrl());
        map.put("model", e.model());
        map.put("temperature", e.temperature());
        map.put("maxTokens", e.maxTokens());
        map.put("timeoutMs", e.timeoutMs());
        map.put("enabled", e.enabled());
        map.put("source", e.source());
        map.put("apiKeyConfigured", StringUtils.hasText(e.apiKey()));
        map.put("apiKeyMasked", mask(e.apiKey()));
        map.put("updatedAt", row == null ? null : row.getUpdateTime());
        map.put("fallbackEnabled", properties.isEnabled());
        return map;
    }

    /**
     * 保存配置（有则更新默认行、无则插入）。
     *
     * @return 保存后的掩码视图
     */
    public Map<String, Object> save(AiConfigRequest request) {
        validate(request);
        AiConfig row = defaultRowQuietly();
        boolean isNew = row == null;
        if (isNew) {
            row = new AiConfig();
            row.setIsDefault(1);
            row.setStatus(request.getEnabled() == null || request.getEnabled() ? 1 : 0);
        } else if (request.getEnabled() != null) {
            row.setStatus(request.getEnabled() ? 1 : 0);
        }
        row.setProvider(StringUtils.hasText(request.getProvider()) ? request.getProvider().trim() : properties.getProvider());
        row.setApiUrl(request.getApiUrl().trim());
        row.setModelName(request.getModel().trim());
        row.setTemperature(BigDecimal.valueOf(request.getTemperature() == null
                ? properties.getTemperature() : request.getTemperature()));
        row.setMaxTokens(request.getMaxTokens() == null ? properties.getMaxTokens() : request.getMaxTokens());
        row.setTimeoutMs(request.getTimeoutMs() == null ? properties.getTimeoutMs() : request.getTimeoutMs());
        // Key 留空 = 保持原值；只有显式填入才覆盖
        if (StringUtils.hasText(request.getApiKey())) {
            row.setApiKey(request.getApiKey().trim());
        }
        try {
            if (isNew) {
                aiConfigMapper.insert(row);
            } else {
                aiConfigMapper.updateById(row);
            }
        } catch (Exception e) {
            log.error("保存大模型配置失败: {}", e.getMessage());
            throw new BusinessException(60031, "保存失败，请确认数据库已执行 ai_config 建表语句：" + e.getMessage());
        }
        clearCache();
        log.info("大模型配置已更新: provider={}, model={}, enabled={}, Key 是否变更={}",
                row.getProvider(), row.getModelName(), row.getStatus(),
                StringUtils.hasText(request.getApiKey()));
        return masked();
    }

    /** 保存后或外部变更后清缓存，让下一次调用立刻读到新配置 */
    public void clearCache() {
        cached = null;
        cachedAt = 0L;
    }

    /** 数据库默认配置行（可能不存在；表不存在时返回 null） */
    public AiConfig defaultRowQuietly() {
        try {
            return aiConfigMapper.selectOne(new LambdaQueryWrapper<AiConfig>()
                    .eq(AiConfig::getIsDefault, 1)
                    .orderByDesc(AiConfig::getUpdateTime)
                    .last("LIMIT 1"));
        } catch (Exception e) {
            // 老库还没建/改表时不影响启动，回落到 yml
            log.debug("读取 ai_config 失败（使用 yml 配置兜底）: {}", e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------

    private Effective load() {
        AiConfig row = defaultRowQuietly();
        if (row == null) {
            return new Effective(
                    properties.getProvider(),
                    properties.getApiUrl(),
                    properties.getApiKey(),
                    properties.getModel(),
                    properties.getTemperature() == null ? 0.7D : properties.getTemperature(),
                    properties.getMaxTokens() == null ? 2048 : properties.getMaxTokens(),
                    properties.getTimeoutMs() == null ? 45000 : properties.getTimeoutMs(),
                    properties.isEnabled(),
                    "YAML",
                    null);
        }
        boolean rowEnabled = row.getStatus() == null || row.getStatus() == 1;
        String rowKey = row.getApiKey();
        // data.sql 预置的整行都是占位符（api.example.com / your-model-name / PLEASE_SET…）。
        // 只要地址和 Key 都还是占位符，就整行视为未配置、直接用 yml，否则会把配好的真地址顶掉。
        if (isPlaceholderApiUrl(row.getApiUrl()) && isPlaceholderKey(rowKey)) {
            return new Effective(
                    properties.getProvider(),
                    properties.getApiUrl(),
                    properties.getApiKey(),
                    properties.getModel(),
                    properties.getTemperature() == null ? 0.7D : properties.getTemperature(),
                    properties.getMaxTokens() == null ? 2048 : properties.getMaxTokens(),
                    properties.getTimeoutMs() == null ? 45000 : properties.getTimeoutMs(),
                    properties.isEnabled(),
                    "YAML",
                    row.getUpdateTime());
        }
        // Key 是占位符但地址是真的：只把 Key 换成 yml 里的真 Key，其余仍用数据库配置。
        String effectiveKey = (StringUtils.hasText(rowKey) && !isPlaceholderKey(rowKey))
                ? rowKey : properties.getApiKey();
        return new Effective(
                StringUtils.hasText(row.getProvider()) ? row.getProvider() : properties.getProvider(),
                StringUtils.hasText(row.getApiUrl()) ? row.getApiUrl() : properties.getApiUrl(),
                effectiveKey,
                StringUtils.hasText(row.getModelName()) ? row.getModelName() : properties.getModel(),
                row.getTemperature() == null ? 0.7D : row.getTemperature().doubleValue(),
                row.getMaxTokens() == null ? 2048 : row.getMaxTokens(),
                row.getTimeoutMs() == null ? 45000 : row.getTimeoutMs(),
                properties.isEnabled() && rowEnabled,
                "DB",
                row.getUpdateTime());
    }

    /** 判断是否是文档里预置的占位 Key（不是真实凭据） */
    private boolean isPlaceholderKey(String key) {
        if (!StringUtils.hasText(key)) {
            return true;
        }
        String upper = key.trim().toUpperCase();
        return upper.contains("PLEASE_SET")
                || upper.contains("CHANGE_ME")
                || upper.contains("YOUR_API_KEY")
                || upper.contains("YOUR-API-KEY")
                || upper.contains("XXXX");
    }

    /** 判断是否是文档里预置的占位地址（api.example.com 之类） */
    private boolean isPlaceholderApiUrl(String url) {
        if (!StringUtils.hasText(url)) {
            return true;
        }
        String lower = url.trim().toLowerCase();
        return lower.contains("api.example.com")
                || lower.contains("example.com")
                || lower.contains("/your-")
                || lower.contains("change-me")
                || lower.contains("placeholder");
    }

    private void validate(AiConfigRequest request) {
        if (request == null) {
            throw new BusinessException(60030, "配置不能为空");
        }
        if (!StringUtils.hasText(request.getApiUrl())
                || !(request.getApiUrl().startsWith("http://") || request.getApiUrl().startsWith("https://"))) {
            throw new BusinessException(60030, "API 地址必须以 http:// 或 https:// 开头");
        }
        if (!StringUtils.hasText(request.getModel())) {
            throw new BusinessException(60030, "模型名称不能为空");
        }
        if (request.getTemperature() != null && (request.getTemperature() < 0 || request.getTemperature() > 2)) {
            throw new BusinessException(60030, "温度参数应在 0 ~ 2 之间");
        }
        if (request.getMaxTokens() != null && request.getMaxTokens() <= 0) {
            throw new BusinessException(60030, "最大 Token 数必须大于 0");
        }
        if (request.getTimeoutMs() != null && request.getTimeoutMs() < 1000) {
            throw new BusinessException(60030, "超时时间不能小于 1000 毫秒");
        }
    }

    /** 掩码：保留前 3 位与后 4 位，中间固定 4 个星号 */
    private String mask(String apiKey) {
        if (!StringUtils.hasText(apiKey)) {
            return "";
        }
        String key = apiKey.trim();
        if (key.length() <= 8) {
            return "****";
        }
        return key.substring(0, 3) + "****" + key.substring(key.length() - 4);
    }
}