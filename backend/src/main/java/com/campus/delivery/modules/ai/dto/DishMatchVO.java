package com.campus.delivery.modules.ai.dto;

import lombok.Builder;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 识别结果联动到的菜品（可直接跳转下单）。
 */
@Data
@Builder
public class DishMatchVO implements Serializable {

    private String dishId;

    private String dishName;

    private BigDecimal price;

    private String image;

    private String shopId;

    private String categoryId;

    private String description;

    private String tags;

    /** ChineseFoodNet 类别编号 */
    private String cfnClass;

    /** 该类别的中文名 */
    private String className;

    private Integer stock;

    /** 0 下架 1 上架 */
    private Integer status;

    private Integer monthlySales;

    private BigDecimal score;

    /** 是否可下单：上架且库存大于 0 */
    private Boolean orderable;

    /** 该菜品所属类别的识别概率（0~1），用于前端展示与排序 */
    private Double classProbability;
}
