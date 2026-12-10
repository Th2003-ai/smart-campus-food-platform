package com.campus.delivery.modules.search.controller;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.search.service.EsSyncService;
import com.campus.delivery.security.RequiresPerm;
import com.campus.delivery.security.RequiresRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** ES 同步管理（管理端）：看状态、手动全量重建 */
@Tag(name = "21-搜索同步", description = "Elasticsearch 索引状态与重建")
@RestController
@RequestMapping("/admin/es")
@RequiredArgsConstructor
@RequiresRole("ADMIN")
@RequiresPerm("admin:all")
public class AdminEsController {

    private final EsSyncService esSyncService;

    @Operation(summary = "ES 索引状态", description = "开关、文档数、上次同步时间")
    @GetMapping("/status")
    public Result<Map<String, Object>> status() {
        return Result.ok(esSyncService.status());
    }

    @Operation(summary = "全量重建索引", description = "清空并重新从数据库同步菜品/店铺/知识库")
    @PostMapping("/sync")
    public Result<Map<String, Object>> sync() {
        return Result.ok(esSyncService.syncAll());
    }
}
