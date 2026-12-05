package com.campus.delivery.modules.ai.dto;

import lombok.Builder;
import lombok.Data;

import java.io.Serializable;
import java.util.List;

/**
 * 单菜品图片识别结果。
 */
@Data
@Builder
public class DishRecognitionResult implements Serializable {

    /** 置信度最高的候选 */
    private DishPrediction best;

    /** top-K 候选，按概率降序 */
    private List<DishPrediction> candidates;

    /** 是否低置信度（best.probability 低于阈值），前端应提示用户手动确认 */
    private Boolean lowConfidence;

    /** 低置信度阈值 */
    private Double threshold;

    /** 原图尺寸，便于前端提示是否裁切过大 */
    private Integer imageWidth;

    private Integer imageHeight;

    /** 服务端耗时（毫秒，含预处理与推理） */
    private Long elapsedMs;

    /** 是否启用了水平翻转 TTA */
    private Boolean tta;

    /** 模型版本标识 */
    private String modelVersion;

    /** 给用户看的提示语 */
    private String tip;

    /**
     * 与食堂在售菜品的联动结果：认出的菜能不能直接下单、不能时如何提醒。
     *
     * <p>识别本身不依赖数据库；菜品库不可用时该字段仍会返回，值为「请手动搜索」。
     */
    private DishLinkageVO linkage;
}
