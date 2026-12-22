package com.campus.delivery.modules.aftersale.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** 售后处理 / 平台仲裁入参 */
@Data
public class AfterSaleHandleRequest {

    /** 平台仲裁时使用：true 同意退款，false 驳回 */
    private Boolean approved;

    @Size(max = 500, message = "处理意见不能超过 500 字")
    private String reply;
}
