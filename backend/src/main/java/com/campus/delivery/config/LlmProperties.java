package com.campus.delivery.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 大模型相关配置（对应 application.yml 的 {@code campus.ai}）。
 *
 * <p>API Key 只存服务端，禁止下发前端（需求文档 6.2 大模型安全）。
 *
 * <p>这里的值作为**兜底默认值**：运行时优先读数据库 {@code ai_config} 表的默认配置
 * （见 {@code AiConfigService}），只有表里没有配置时才回落到本类。
 * 这样管理端改模型 / Key 不需要重启，而本地开发不建表也能跑。
 */
@Data
@Component
@ConfigurationProperties(prefix = "campus.ai")
public class LlmProperties {

    /** 是否启用大模型能力；关闭时所有 AI 接口走降级逻辑 */
    private boolean enabled = true;

    /** 服务商标识，便于后台切换与结果追溯 */
    private String provider = "openai-compatible";

    /** API 地址 */
    private String apiUrl;

    /** API Key（加密存储，不返回前端） */
    private String apiKey;

    /** 模型名称 */
    private String model;

    /** 温度参数 */
    private Double temperature = 0.7D;

    /** 最大输出 Token */
    private Integer maxTokens = 2048;

    /**
     * 非流式请求的读超时（毫秒）。
     *
     * <p>原来 connect 与 read 共用一个 15 秒：整段生成式请求（AI 点餐、经营报告）
     * 实测要 20 秒上下，15 秒必然超时降级。现在拆开：连接 3 秒、非流式 45 秒。
     */
    private Integer timeoutMs = 45000;

    /** 建立连接超时（毫秒）：连不上要快速失败，不能占着线程等 */
    private Integer connectTimeoutMs = 3000;

    /** 流式请求「两段增量之间」的最大间隔（毫秒）；模型思考时可能十几秒不出字 */
    private Integer streamReadTimeoutMs = 60000;

    /** 失败重试次数（不含首次）；只对 5xx / 超时 / 连接异常重试 */
    private Integer retryTimes = 1;

    /** 同时对上游发起的最大请求数，超过排队 3 秒后直接提示繁忙 */
    private Integer maxConcurrent = 8;

    /**
     * 是否请求 {@code response_format: json_object}。
     *
     * <p>支持的服务商能显著提升 JSON 合法率；不支持时第一次 400 会自动去掉该参数并记住 10 分钟，
     * 不会让功能一直失败。
     */
    private Boolean jsonMode = true;

    /** 是否把每次调用写入 {@code ai_call_log}（含 token 与耗时） */
    private Boolean callLogEnabled = true;

    /** 熔断阈值：连续失败多少次后进入熔断 */
    private Integer circuitFailureThreshold = 5;

    /** 熔断持续秒数：期间直接降级，不再打上游 */
    private Integer circuitOpenSeconds = 30;

    /** 多轮对话上下文保留轮数（滑动窗口） */
    private Integer contextRounds = 6;

    /** 外部提示词目录（可选）：存在时覆盖 classpath 里的同名模板，便于不重启改文案 */
    private String promptPath;

    /**
     * 是否开启「思考模式」（仅部分模型支持，如 qwen3.x）。
     *
     * <p>null 表示不传该参数（走模型默认）。客服/点餐这类任务不需要推理，
     * 关闭后实测延迟从 3.9 秒降到 1.3 秒、Token 从 212 降到 38。
     * 换个不支持该参数的模型时，把它改回 null 即可，不会报 400。
     */
    private Boolean thinking;
}