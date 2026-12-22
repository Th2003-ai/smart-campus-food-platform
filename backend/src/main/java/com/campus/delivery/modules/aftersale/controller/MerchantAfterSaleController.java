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

/** 商家端售后接口 */
@Tag(name = "15-商家售后", description = "商家处理本店售后申请")
@RestController
@RequestMapping("/merchant/after-sales")
@RequiredArgsConstructor
public class MerchantAfterSaleController {

    private final AfterSaleService afterSaleService;

    @Operation(summary = "本店售后列表")
    @GetMapping
    @RequiresRole("MERCHANT")
    public Result<PageResult<AfterSale>> list(@RequestParam(required = false) Integer status,
                                              @RequestParam(defaultValue = "1") long pageNum,
                                              @RequestParam(defaultValue = "10") long pageSize) {
        return Result.ok(afterSaleService.merchantPage(status, pageNum, pageSize));
    }

    @Operation(summary = "商家同意售后并退款")
    @PostMapping("/{id}/approve")
    @RequiresRole("MERCHANT")
    public Result<AfterSale> approve(@PathVariable String id,
                                     @Valid @RequestBody(required = false) AfterSaleHandleRequest request) {
        String reply = request == null ? null : request.getReply();
        return Result.ok(afterSaleService.approveByMerchant(id, UserContext.getUserId(), reply));
    }

    @Operation(summary = "商家拒绝售后，转平台仲裁")
    @PostMapping("/{id}/reject")
    @RequiresRole("MERCHANT")
    public Result<AfterSale> reject(@PathVariable String id,
                                    @Valid @RequestBody(required = false) AfterSaleHandleRequest request) {
        String reply = request == null ? null : request.getReply();
        return Result.ok(afterSaleService.rejectByMerchant(id, UserContext.getUserId(), reply));
    }
}
