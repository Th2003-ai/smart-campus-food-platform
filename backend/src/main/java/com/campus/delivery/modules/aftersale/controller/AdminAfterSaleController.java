package com.campus.delivery.modules.aftersale.controller;

import com.campus.delivery.common.api.PageResult;
import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.aftersale.dto.AfterSaleHandleRequest;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端售后仲裁 */
@Tag(name = "16-平台售后", description = "平台仲裁售后申请")
@RestController
@RequestMapping("/admin/after-sales")
@RequiredArgsConstructor
public class AdminAfterSaleController {

    private final AfterSaleService afterSaleService;

    @Operation(summary = "全部售后列表")
    @GetMapping
    @RequiresRole("ADMIN")
    public Result<PageResult<AfterSale>> list(@RequestParam(required = false) Integer status,
                                              @RequestParam(defaultValue = "1") long pageNum,
                                              @RequestParam(defaultValue = "10") long pageSize) {
        return Result.ok(afterSaleService.adminPage(status, pageNum, pageSize));
    }

    @Operation(summary = "平台仲裁：同意退款或驳回")
    @PostMapping("/{id}/arbitrate")
    @RequiresRole("ADMIN")
    public Result<AfterSale> arbitrate(@PathVariable String id,
                                       @Valid @RequestBody AfterSaleHandleRequest request) {
        boolean approved = Boolean.TRUE.equals(request.getApproved());
        return Result.ok(afterSaleService.arbitrate(id, UserContext.getUserId(), approved, request.getReply()));
    }
}
