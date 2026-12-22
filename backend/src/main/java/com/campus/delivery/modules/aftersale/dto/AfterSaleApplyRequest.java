package com.campus.delivery.modules.aftersale.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** 学生提交售后申请 */
@Data
public class AfterSaleApplyRequest {

    @NotBlank(message = "订单不能为空")
    @Size(max = 32, message = "订单ID过长")
    private String orderId;

    @NotBlank(message = "请选择售后原因")
    @Size(max = 200, message = "售后原因过长")
    private String reason;

    @Size(max = 500, message = "问题描述不能超过 500 字")
    private String description;

    @Size(max = 6, message = "最多上传 6 张凭证")
    private List<@Size(max = 255, message = "凭证地址过长") String> evidence;

    /** 默认 REFUND；保留扩展点 */
    private String type;
}
