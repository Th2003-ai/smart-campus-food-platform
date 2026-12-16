package com.campus.delivery.modules.ai.controller;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.ai.client.LlmCircuitBreaker;
import com.campus.delivery.modules.ai.client.LlmClient;
import com.campus.delivery.modules.ai.dto.AiConfigRequest;
import com.campus.delivery.modules.ai.prompt.PromptTemplates;
import com.campus.delivery.modules.ai.service.AiCallLogService;
import com.campus.delivery.modules.ai.service.AiConfigService;
import com.campus.delivery.security.RequiresRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理端「AI 配置与观测」接口。
 *
 * <p>补的是一整块空白：以前模型、Key、提示词只能改 yml 并重启；
 * 调用是否成功、花了多少 Token、延迟多少，全都看不到。
 *
 * <p>安全：Key 永远不返回原文（只返回掩码与「是否已配置」）；
 * 所有接口都要求 ADMIN 角色。
 */
@Tag(name = "25-管理端·AI 配置与观测", description = "模型配置热更新、连通性自检、调用统计与提示词管理")
@RestController
@RequestMapping("/admin/ai")
@RequiredArgsConstructor
@RequiresRole("ADMIN")
public class AdminAiController {

    private final AiConfigService aiConfigService;
    private final AiCallLogService aiCallLogService;
    private final LlmClient llmClient;
    private final LlmCircuitBreaker circuitBreaker;
    private final PromptTemplates promptTemplates;

    @Operation(summary = "读取模型配置", description = "Key 只返回掩码；source 表示当前生效的是 DB 还是 YAML")
    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        return Result.ok(aiConfigService.masked());
    }

    @Operation(summary = "保存模型配置", description = "保存后最多 60 秒生效；apiKey 留空表示保持原值")
    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody AiConfigRequest request) {
        return Result.ok(aiConfigService.save(request));
    }

    @Operation(summary = "AI 健康状态", description = "不真正调用上游：配置来源、熔断状态、累计调用统计")
    @GetMapping("/health")
    public Result<Map<String, Object>> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("available", llmClient.available());
        result.put("modelVersion", llmClient.modelVersion());
        result.put("config", aiConfigService.masked());
        result.put("circuit", circuitBreaker.snapshot());
        result.put("metrics", aiCallLogService.snapshot());
        return Result.ok(result);
    }

    @Operation(summary = "测试连接", description = "真正请求一次上游，返回延迟与模型回复；失败返回错误码")
    @PostMapping("/test")
    public Result<Map<String, Object>> test() {
        return Result.ok(llmClient.ping());
    }

    @Operation(summary = "最近的 AI 调用记录", description = "含能力、模型、Token、耗时、错误码")
    @GetMapping("/calls")
    public Result<List<Map<String, Object>>> calls(@RequestParam(defaultValue = "50") int limit) {
        return Result.ok(aiCallLogService.recent(limit));
    }

    @Operation(summary = "提示词模板清单", description = "名称、字符数、版本号、来源（classpath / 外部目录）")
    @GetMapping("/prompts")
    public Result<List<Map<String, Object>>> prompts() {
        return Result.ok(promptTemplates.snapshot());
    }

    @Operation(summary = "重载提示词模板", description = "从 classpath 与外部目录重新读取，不需要重启")
    @PostMapping("/prompts/reload")
    public Result<List<Map<String, Object>>> reloadPrompts() {
        promptTemplates.reload();
        return Result.ok(promptTemplates.snapshot());
    }
}