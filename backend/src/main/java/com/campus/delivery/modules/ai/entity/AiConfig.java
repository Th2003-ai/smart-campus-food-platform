package com.campus.delivery.modules.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 大模型配置（表 {@code ai_config}）。
 *
 * <p>这张表在 schema.sql 里一直存在，但此前**没有任何代码读它**：模型、地址、Key
 * 全部写死在 yml，改一次模型就得重启服务。现在由 {@code AiConfigService}
 * 读取 {@code is_default = 1 且 status = 1} 的那一行作为运行时配置，
 * 管理端保存后最多 60 秒生效。
 *
 * <p>安全约定：{@code apiKey} 只允许写、不允许原样返回前端；
 * 查询接口一律返回掩码（如 {@code sk-****abcd}）。
 */
@Data
@TableName("ai_config")
public class AiConfig implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    /** 服务商标识：openai-compatible / dashscope / deepseek ... */
    private String provider;

    private String apiUrl;

    /** 与 yml 里的 model 对应 */
    private String modelName;

    /** 加密或明文存储的 Key，禁止下发前端 */
    private String apiKey;

    private BigDecimal temperature;

    private Integer maxTokens;

    private Integer timeoutMs;

    /** 是否默认配置：0 否 1 是 */
    private Integer isDefault;

    /** 0 停用 1 启用 */
    private Integer status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}