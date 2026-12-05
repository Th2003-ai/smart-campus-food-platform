package com.campus.delivery.modules.ai.dto;

import lombok.Data;

/**
 * 管理端修改大模型配置的入参。
 *
 * <p>{@code apiKey} 留空表示「保持原 Key 不变」，这样管理端可以在不回显密钥的前提下
 * 只改模型或温度；要更换 Key 就直接填新值。
 */
@Data
public class AiConfigRequest {

    private String provider;

    private String apiUrl;

    private String model;

    /** 留空 = 不修改 */
    private String apiKey;

    private Double temperature;

    private Integer maxTokens;

    private Integer timeoutMs;

    /** 是否启用这套配置（落库为 status 1/0） */
    private Boolean enabled;
}