package com.campus.delivery.modules.ai.dto;

import lombok.Builder;
import lombok.Data;

import java.io.Serializable;
import java.util.List;

/**
 * 识别结果与食堂在售菜品的联动信息。
 *
 * <p>四种情况都要给前端明确提示：
 * <ol>
 *   <li>认出了，且食堂在售 → 直接给「去下单」；</li>
 *   <li>认出了，食堂有这道菜但已下架/售罄 → 告知不可下单；</li>
 *   <li>认出了，但食堂没有这道菜 → 提醒，并给相近可选；</li>
 *   <li>以上都没有 → 提醒用户换一道菜或手动搜索。</li>
 * </ol>
 */
@Data
@Builder
public class DishLinkageVO implements Serializable {

    /** 识别出的菜名（208 类中文名） */
    private String recognizedName;

    /** 识别出的类别编号 */
    private String recognizedCode;

    /** 食堂是否存在该类别菜品（不论上下架） */
    private Boolean matched;

    /** 是否存在可下单的菜品 */
    private Boolean orderable;

    /** 给用户看的提示语，四种情况各不相同 */
    private String message;

    /** 该类别在食堂的菜品 */
    private List<DishMatchVO> dishes;

    /** 相近类别中食堂在售的菜品，最多 4 个 */
    private List<DishMatchVO> alternatives;

    /** 本店可被识别的菜品数（有 cfn_class 的菜品数量），用于提示可识别范围 */
    private Integer recognizableDishCount;
}
