package com.campus.delivery.modules.ai.controller;

import com.campus.delivery.common.api.Result;
import com.campus.delivery.config.DishVisionProperties;
import com.campus.delivery.modules.ai.dto.DishLinkageVO;
import com.campus.delivery.modules.ai.dto.DishRecognitionResult;
import com.campus.delivery.modules.ai.service.DishMatchService;
import com.campus.delivery.modules.ai.vision.DishRecognizer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Set;

/**
 * 菜品图像识别接口。
 *
 * <p>用途：用户拍一张<b>单个菜品</b>的照片，识别它属于 ChineseFoodNet 208 类中的哪一道菜，
 * 返回 top-K 候选与置信度。可用于「拍照识菜 → 找到对应菜品 → 跳转下单」。
 *
 * <p>注意：这是<b>单菜品</b>分类模型。多菜同框（例如整盘套餐）会输出单一错误结果，
 * 前端需引导用户对准一道菜拍摄。
 */
@Slf4j
@Tag(name = "11-AI·菜品识别", description = "上传单张菜品图片，返回 top-K 候选菜名与置信度")
@RestController
@RequestMapping("/ai/dish")
@RequiredArgsConstructor
public class DishVisionController {

    /** 业务码段 6xxxx 属于 AI 能力（见 docs/03-接口规范与协作约定.md） */
    private static final int ERR_NO_FILE = 60001;
    private static final int ERR_BAD_FORMAT = 60002;
    private static final int ERR_MODEL_UNAVAILABLE = 60003;
    private static final int ERR_RECOGNIZE_FAILED = 60004;

    private static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final Set<String> ALLOWED_TYPES = Set.of(
            "image/jpeg", "image/jpg", "image/png", "image/webp", "image/bmp");

    private final DishRecognizer recognizer;
    private final DishMatchService dishMatchService;
    private final DishVisionProperties props;

    @Operation(summary = "单菜品图片识别",
            description = "multipart/form-data，字段名 file；可选 topK（1~20，默认 5）、shopId（限定食堂，不传则全平台）")
    @PostMapping("/recognize")
    public Result<DishRecognitionResult> recognize(
            @RequestPart("file") MultipartFile file,
            @RequestParam(required = false) Integer topK,
            @RequestParam(required = false) String shopId) {

        if (file == null || file.isEmpty()) {
            return Result.fail(ERR_NO_FILE, "请上传要识别的菜品图片");
        }
        if (file.getSize() > MAX_BYTES) {
            return Result.fail(ERR_NO_FILE, "图片不能超过 10MB");
        }
        String contentType = file.getContentType();
        if (contentType != null && !ALLOWED_TYPES.contains(contentType.toLowerCase())) {
            return Result.fail(ERR_BAD_FORMAT, "仅支持 JPG / PNG / WebP / BMP 格式的图片");
        }
        String reason = recognizer.unavailableReason();
        if (reason != null) {
            return Result.fail(ERR_MODEL_UNAVAILABLE, reason);
        }

        try {
            byte[] bytes = file.getBytes();
            int k = topK == null ? props.getTopK() : Math.min(Math.max(topK, 1), 20);
            DishRecognitionResult result = recognizer.recognize(bytes, k);
            attachLinkage(result, shopId);
            log.debug("菜品识别完成：best={}({}) 联动={} 耗时={}ms",
                    result.getBest().getName(), result.getBest().getProbability(),
                    result.getLinkage() == null ? "-" : result.getLinkage().getMatched(),
                    result.getElapsedMs());
            return Result.ok(result);
        } catch (IOException e) {
            log.warn("图片解码失败: {}", e.getMessage());
            return Result.fail(ERR_BAD_FORMAT, "图片解析失败，请换一张清晰的照片");
        } catch (Exception e) {
            log.error("菜品识别失败", e);
            return Result.fail(ERR_RECOGNIZE_FAILED, "识别服务暂时不可用，请稍后重试");
        }
    }

    /**
     * 识别成功后补充「这道菜在食堂能不能点到」。
     *
     * <p>菜品库异常不能影响识别结果本身，因此这里吞掉异常并降级为提示语。
     */
    private void attachLinkage(DishRecognitionResult result, String shopId) {
        try {
            result.setLinkage(dishMatchService.link(result.getBest(), result.getCandidates(), shopId));
        } catch (Exception e) {
            log.warn("识别结果联动菜品失败（已降级，不影响识别）: {}", e.getMessage());
            result.setLinkage(DishLinkageVO.builder()
                    .recognizedName(result.getBest().getName())
                    .recognizedCode(result.getBest().getCode())
                    .matched(false)
                    .orderable(false)
                    .message("识别成功，但菜品库暂时不可用，请手动搜索下单")
                    .dishes(java.util.List.of())
                    .alternatives(java.util.List.of())
                    .recognizableDishCount(0)
                    .build());
        }
    }
}
