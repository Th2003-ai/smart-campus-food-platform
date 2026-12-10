package com.campus.delivery.modules.log.controller;

import com.campus.delivery.common.api.PageResult;
import com.campus.delivery.common.api.Result;
import com.campus.delivery.common.api.ResultCode;
import com.campus.delivery.modules.log.dto.OperationLogView;
import com.campus.delivery.modules.log.service.OperationLogService;
import com.campus.delivery.security.RequiresRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 管理端操作日志查询。主责：成员4（平台基础）。
 *
 * <p>日志由 {@code OperationLogAspect} 自动写入，本控制器只负责查询与清理。
 */
@Tag(name = "19-管理端·操作日志", description = "写操作审计记录的查询、详情与定期清理")
@RestController
@RequestMapping("/admin/logs")
@RequiresRole("ADMIN")
@RequiredArgsConstructor
public class AdminLogController {

    private final OperationLogService operationLogService;

    @Operation(summary = "分页查询操作日志",
            description = "支持按操作人ID、模块、关键字（操作描述/对象ID/明细）和时间范围筛选")
    @GetMapping
    public Result<PageResult<OperationLogView>> page(
            @RequestParam(defaultValue = "1") long pageNum,
            @RequestParam(defaultValue = "20") long pageSize,
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String module,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime) {
        return Result.ok(operationLogService.page(
                pageNum, pageSize, userId, module, keyword, startTime, endTime));
    }

    @Operation(summary = "日志模块筛选项")
    @GetMapping("/modules")
    public Result<List<String>> modules() {
        return Result.ok(operationLogService.modules());
    }

    @Operation(summary = "操作日志详情")
    @GetMapping("/{id}")
    public Result<OperationLogView> detail(@PathVariable String id) {
        OperationLogView view = operationLogService.detail(id);
        return view == null ? Result.fail(ResultCode.NOT_FOUND) : Result.ok(view);
    }

    @Operation(summary = "清理历史日志", description = "删除 beforeDays 天之前的日志，最少保留 7 天")
    @DeleteMapping
    public Result<Integer> clean(@RequestParam(defaultValue = "30") int beforeDays) {
        return Result.ok(operationLogService.cleanBefore(beforeDays));
    }
}
