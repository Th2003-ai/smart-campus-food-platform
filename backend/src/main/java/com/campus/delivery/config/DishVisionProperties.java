package com.campus.delivery.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 菜品图像识别配置。
 *
 * <p>模型为 ChineseFoodNet 208 类 ResNet50，训练侧预处理为
 * {@code Resize(短边 329) -> CenterCrop(288) -> /255 -> Normalize(ImageNet)}，
 * 后端必须逐像素对齐，详见 {@code DishImagePreprocessor}。
 */
@Data
@Component
@ConfigurationProperties(prefix = "campus.ai.vision")
public class DishVisionProperties {

    /** 总开关；关闭后接口返回业务异常而不加载模型 */
    private boolean enabled = true;

    /** ONNX 模型路径，支持 classpath: 前缀与文件系统路径 */
    private String modelPath = "./models/dish.onnx";

    /** 类别中文名，一行一个，顺序即 index */
    private String labelsLocation = "classpath:ai/labels_zh.txt";

    /** 模型输入边长；启动时会用 ONNX 实际输入校验并自动纠正 */
    private int inputSize = 288;

    /** 预处理短边缩放值；<=0 时按 inputSize * 256 / 224 推导（与训练一致） */
    private int resizeShortSide = 0;

    /** 默认返回的候选数 */
    private int topK = 5;

    /** 水平翻转 TTA：准确率 +0.3 个点，耗时翻倍 */
    private boolean ttaFlip = true;

    /** 低于该置信度视为不可靠，前端提示用户手动确认 */
    private double lowConfidenceThreshold = 0.35;

    /** 推理线程数；<=0 时按 CPU 核数一半 */
    private int threads = 0;

    /** 返回给前端的模型版本号 */
    private String modelVersion = "chinesefoodnet-resnet50-288-v1";
}
