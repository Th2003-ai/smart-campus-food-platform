package com.campus.delivery.modules.aftersale.controller;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.aftersale.dto.AfterSaleApplyRequest;
import com.campus.delivery.modules.aftersale.entity.AfterSale;
import com.campus.delivery.modules.aftersale.service.AfterSaleService;
import com.campus.delivery.security.RequiresRole;
import com.campus.delivery.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 学生端售后接口 */
@Tag(name = "14-售后服务", description = "学生提交、查看、撤销售后申请")
@RestController
@RequestMapping("/after-sales")
@RequiredArgsConstructor
public class AfterSaleController {

    private final AfterSaleService afterSaleService;

    @Operation(summary = "提交售后申请")
    @PostMapping
    @RequiresRole("STUDENT")
    public Result<AfterSale> apply(@Valid @RequestBody AfterSaleApplyRequest request) {
        return Result.ok(afterSaleService.apply(UserContext.getUserId(), request));
    }

    @Operation(summary = "我的售后列表")
    @GetMapping
    @RequiresRole("STUDENT")
    public Result<List<AfterSale>> list() {
        return Result.ok(afterSaleService.listMine(UserContext.getUserId()));
    }

    @Operation(summary = "撤销售后申请")
    @PostMapping("/{id}/cancel")
    @RequiresRole("STUDENT")
    public Result<AfterSale> cancel(@PathVariable String id) {
        return Result.ok(afterSaleService.cancelByStudent(id, UserContext.getUserId()));
    }
}
