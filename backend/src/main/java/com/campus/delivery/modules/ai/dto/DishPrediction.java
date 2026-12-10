package com.campus.delivery.modules.ai.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 单个候选菜品的识别结果。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DishPrediction implements Serializable {

    /** 模型输出下标 0~207 */
    private Integer index;

    /** 类别编号，与 ChineseFoodNet 官方顺序一致，如 "153" */
    private String code;

    /** 中文菜名，如 "肉酱意大利面" */
    private String name;

    /** softmax 概率，0~1 */
    private Double probability;
}
