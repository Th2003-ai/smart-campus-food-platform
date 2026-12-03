package com.campus.delivery.modules.log.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.log.entity.OperationLog;
import com.campus.delivery.modules.log.service.OperationLogService;
import com.campus.delivery.security.RequiresRole;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 操作日志查询（管理端）。 */
@RestController
@RequestMapping("/admin/logs")
@RequiresRole("ADMIN")
@RequiredArgsConstructor
public class OperationLogController {

    private final OperationLogService operationLogService;

    @Operation(summary = "操作日志分页", description = "按时间倒序，可按模块过滤")
    @GetMapping
    public Result<Page<OperationLog>> page(@RequestParam(defaultValue = "1") int pageNum,
                                           @RequestParam(defaultValue = "20") int pageSize,
                                           @RequestParam(required = false) String module) {
        return Result.ok(operationLogService.page(pageNum, pageSize, module));
    }
}
