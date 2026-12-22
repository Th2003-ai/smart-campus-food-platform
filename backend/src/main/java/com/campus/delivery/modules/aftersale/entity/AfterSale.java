package com.campus.delivery.modules.aftersale.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 售后申请单 */
@Data
@TableName("after_sale")
public class AfterSale implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    private String afterSaleNo;

    private String orderId;

    private String orderNo;

    private String userId;

    private String merchantId;

    /** 售后类型：REFUND 全额退款 */
    private String type;

    private String reason;

    private String description;

    /** 举证材料 URL 的 JSON 数组 */
    private String evidence;

    private BigDecimal applyAmount;

    private BigDecimal approvedAmount;

    /** 0 待商家处理，1 待平台仲裁，2 已退款，3 已驳回，4 已撤销 */
    private Integer status;

    private String merchantReply;

    private String platformReply;

    private String handlerId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private LocalDateTime finishTime;
}
