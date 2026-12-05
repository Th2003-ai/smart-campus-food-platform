package com.campus.delivery.modules.ai.vision;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import com.campus.delivery.config.DishVisionProperties;
import com.campus.delivery.modules.ai.dto.DishPrediction;
import com.campus.delivery.modules.ai.dto.DishRecognitionResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 菜品图像识别服务：加载 ONNX 模型并推理。
 *
 * <p>模型：ChineseFoodNet 208 类 ResNet50，输入 {@code [batch,3,288,288]}，
 * 输出 {@code [batch,208]} logits。官方 test top1 = 79.92%（单视角）/
 * 80.22%（水平翻转 TTA，默认开启）。
 *
 * <p>模型采用<b>懒加载</b>：仓库里没有模型文件时应用仍可正常启动（其他成员开发不受影响），
 * 只有调用识别接口时才返回明确错误。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DishRecognizer {

    private final DishVisionProperties props;
    private final DishImagePreprocessor preprocessor;
    private final ResourceLoader resourceLoader;

    private final Object initLock = new Object();

    private volatile boolean ready;
    private volatile String initError;

    private OrtEnvironment env;
    private OrtSession session;
    private String inputName;
    private int inputSize;
    private int resizeShortSide;
    private List<String> labels;
    /** 实际解析到的模型位置（可能是配置值，也可能是兜底路径） */
    private volatile String resolvedModelPath;

    /** 模型是否可用；不可用时返回原因 */
    public String unavailableReason() {
        ensureReady();
        return ready ? null : initError;
    }

    /**
     * 识别一张图片。
     *
     * @param bytes 原始图片字节
     * @param topK  返回候选数，<=0 时取配置默认值
     */
    public DishRecognitionResult recognize(byte[] bytes, int topK) throws IOException {
        ensureReady();
        if (!ready) {
            throw new IllegalStateException(initError);
        }

        long start = System.currentTimeMillis();
        BufferedImage img = preprocessor.decode(bytes);
        int k = topK > 0 ? topK : props.getTopK();
        k = Math.min(Math.max(k, 1), labels.size());

        float[] probs = new float[labels.size()];
        boolean[] flips = props.isTtaFlip() ? new boolean[]{false, true} : new boolean[]{false};
        for (boolean flip : flips) {
            float[] data = preprocessor.toTensor(img, resizeShortSide, inputSize, flip);
            float[] viewProbs = forward(data);
            for (int i = 0; i < probs.length; i++) {
                probs[i] += viewProbs[i];
            }
        }
        for (int i = 0; i < probs.length; i++) {
            probs[i] /= flips.length;
        }

        List<DishPrediction> all = new ArrayList<>(probs.length);
        for (int i = 0; i < probs.length; i++) {
            all.add(DishPrediction.builder()
                    .index(i)
                    .code(String.format("%03d", i))
                    .name(labels.get(i))
                    .probability(round(probs[i]))
                    .build());
        }
        all.sort((a, b) -> Double.compare(b.getProbability(), a.getProbability()));
        List<DishPrediction> top = new ArrayList<>(all.subList(0, k));

        DishPrediction best = top.get(0);
        boolean low = best.getProbability() < props.getLowConfidenceThreshold();
        long elapsed = System.currentTimeMillis() - start;

        return DishRecognitionResult.builder()
                .best(best)
                .candidates(top)
                .lowConfidence(low)
                .threshold(props.getLowConfidenceThreshold())
                .imageWidth(img.getWidth())
                .imageHeight(img.getHeight())
                .elapsedMs(elapsed)
                .tta(props.isTtaFlip())
                .modelVersion(props.getModelVersion())
                .tip(buildTip(best, low))
                .build();
    }

    private String buildTip(DishPrediction best, boolean low) {
        if (low) {
            return "这张图不太确定，请只拍一道菜、避免多菜同框或遮挡后重试";
        }
        if (best.getProbability() >= 0.8) {
            return "识别把握较大";
        }
        return "已给出最可能的几道菜，可点选正确的一项";
    }

    private static double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    /** 单视角前向，返回 softmax 概率 */
    private float[] forward(float[] data) {
        long[] shape = {1, 3, inputSize, inputSize};
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape);
             OrtSession.Result result = session.run(Collections.singletonMap(inputName, tensor))) {
            float[][] logits = (float[][]) result.get(0).getValue();
            return softmax(logits[0]);
        } catch (OrtException e) {
            throw new IllegalStateException("模型推理失败: " + e.getMessage(), e);
        }
    }

    private static float[] softmax(float[] logits) {
        float max = Float.NEGATIVE_INFINITY;
        for (float v : logits) {
            if (v > max) {
                max = v;
            }
        }
        double sum = 0;
        float[] out = new float[logits.length];
        for (int i = 0; i < logits.length; i++) {
            out[i] = (float) Math.exp(logits[i] - max);
            sum += out[i];
        }
        for (int i = 0; i < out.length; i++) {
            out[i] /= (float) sum;
        }
        return out;
    }

    private void ensureReady() {
        if (ready) {
            return;
        }
        synchronized (initLock) {
            if (ready) {
                return;
            }
            if (!props.isEnabled()) {
                initError = "菜品识别功能已在配置中关闭（campus.ai.vision.enabled=false）";
                return;
            }
            try {
                doInit();
                ready = true;
                initError = null;
                log.info("菜品识别模型加载完成：path={}, input={}x{}, 类别={}, TTA={}",
                        resolvedModelPath, inputSize, inputSize, labels.size(), props.isTtaFlip());
            } catch (Exception e) {
                initError = "菜品识别模型加载失败：" + e.getMessage();
                log.error("菜品识别模型加载失败", e);
            }
        }
    }

    private void doInit() throws Exception {
        Resource model = resolveModel();
        Resource labelRes = resourceLoader.getResource(normalizeLocation(props.getLabelsLocation()));
        if (!labelRes.exists()) {
            throw new IOException("类别标签文件不存在：" + props.getLabelsLocation());
        }
        this.labels = readLabels(labelRes);

        this.env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        int threads = props.getThreads() > 0
                ? props.getThreads()
                : Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
        options.setIntraOpNumThreads(threads);
        try (InputStream in = model.getInputStream()) {
            byte[] modelBytes = in.readAllBytes();
            this.session = env.createSession(modelBytes, options);
        }

        Map<String, ai.onnxruntime.NodeInfo> inputs = session.getInputInfo();
        String name = inputs.keySet().iterator().next();
        this.inputName = name;
        long[] shape = ((TensorInfo) inputs.get(name).getInfo()).getShape();
        int modelSize = (shape.length == 4 && shape[2] > 0) ? (int) shape[2] : props.getInputSize();
        if (modelSize != props.getInputSize()) {
            log.warn("配置 inputSize={} 与 ONNX 实际输入 {} 不一致，以后者为准", props.getInputSize(), modelSize);
        }
        this.inputSize = modelSize;
        this.resizeShortSide = props.getResizeShortSide() > 0
                ? props.getResizeShortSide()
                : (int) (inputSize * 256.0 / 224.0);
        long outClasses = ((TensorInfo) session.getOutputInfo().values().iterator().next().getInfo())
                .getShape()[1];
        if (outClasses > 0 && outClasses != labels.size()) {
            throw new IOException("模型输出维度 " + outClasses + " 与标签数 " + labels.size() + " 不一致");
        }
    }

    private static String normalizeLocation(String location) {
        if (location.startsWith("classpath:") || location.startsWith("file:")
                || location.startsWith("http:") || location.startsWith("https:")) {
            return location;
        }
        return "file:" + location;
    }

    /**
     * 候选路径：兼容「以项目根为工作目录」（IDEA 默认）与「以 backend 为工作目录」两种启动方式。
     *
     * <p>配置的路径优先；找不到时依次尝试下列位置，并把实际使用的路径打到日志里，
     * 避免出现「模型明明在，却报文件不存在」。
     */
    private static final String[] MODEL_FALLBACKS = {
            "./models/dish.onnx",
            "./backend/models/dish.onnx",
            "../models/dish.onnx",
            "classpath:ai/dish.onnx",
    };

    private Resource resolveModel() throws IOException {
        List<String> tried = new ArrayList<>();
        String configured = props.getModelPath();
        if (StringUtils.hasText(configured)) {
            Resource r = resourceLoader.getResource(normalizeLocation(configured));
            if (r.exists()) {
                resolvedModelPath = configured;
                return r;
            }
            tried.add(configured);
        }
        for (String candidate : MODEL_FALLBACKS) {
            Resource r = resourceLoader.getResource(normalizeLocation(candidate));
            if (r.exists()) {
                resolvedModelPath = candidate;
                log.info("模型路径 {} 不存在，自动改用 {}", configured, candidate);
                return r;
            }
            tried.add(candidate);
        }
        throw new IOException("模型文件不存在，已尝试：" + String.join("、", tried)
                + "。请把 model.onnx 放到 backend/models/dish.onnx，或设置环境变量 DISH_MODEL_PATH");
    }

    private static List<String> readLabels(Resource res) throws IOException {
        List<String> list = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(res.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String name = line.strip();
                if (!name.isEmpty()) {
                    list.add(name);
                }
            }
        }
        if (list.isEmpty()) {
            throw new IOException("标签文件为空");
        }
        return list;
    }
}
