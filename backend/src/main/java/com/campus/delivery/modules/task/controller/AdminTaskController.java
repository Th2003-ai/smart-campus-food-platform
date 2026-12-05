package com.campus.delivery.modules.task.controller;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.task.service.TaskRegistry;
import com.campus.delivery.modules.task.support.TaskResult;
import com.campus.delivery.security.RequiresRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 管理端「任务中心」接口。
 *
 * <p>解决的问题：以前定时任务只有一行日志，跑没跑、跑成没跑成、积压有多少，
 * 只能翻服务器日志。现在把「任务清单 + 上次结果 + 执行记录 + 开关 + 手动触发」
 * 都做成接口，运维页面直接展示。
 *
 * <p>手动触发与自动触发走同一条 {@code TaskRunner} 链路（分布式锁 + 执行记录），
 * 所以连点不会把任务跑重，谁在什么时候点过也能在记录里查到。
 */
@Tag(name = "24-管理端·定时任务", description = "任务清单、执行记录、开关与手动触发")
@RestController
@RequestMapping("/admin/tasks")
@RequiredArgsConstructor
@RequiresRole("ADMIN")
public class AdminTaskController {

    private final TaskRegistry taskRegistry;

    @Operation(summary = "任务清单", description = "含调度说明、开关状态与最近一次执行结果")
    @GetMapping
    public Result<List<Map<String, Object>>> list() {
        return Result.ok(taskRegistry.list());
    }

    @Operation(summary = "执行记录", description = "taskName 为空时返回全部任务的最近记录")
    @GetMapping("/logs")
    public Result<List<Map<String, Object>>> logs(@RequestParam(required = false) String taskName,
                                                  @RequestParam(defaultValue = "50") int limit) {
        return Result.ok(taskRegistry.logs(taskName, limit));
    }

    @Operation(summary = "手动触发一次任务", description = "忽略开关；仍走分布式锁，重复点击不会重复执行")
    @PostMapping("/{name}/run")
    public Result<TaskResult> run(@PathVariable String name) {
        return Result.ok(taskRegistry.trigger(name));
    }

    @Operation(summary = "开启/关闭任务", description = "写 sys_config，30 秒内生效，无需重启")
    @PutMapping("/{name}/enabled")
    public Result<Void> toggle(@PathVariable String name, @RequestParam boolean enabled) {
        taskRegistry.setEnabled(name, enabled);
        return Result.ok();
    }
}