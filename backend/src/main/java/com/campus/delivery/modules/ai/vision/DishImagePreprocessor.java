package com.campus.delivery.modules.ai.vision;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 图片预处理：与训练侧 torchvision 流水线逐像素对齐。
 *
 * <p>训练侧（Python）：
 * <pre>
 *   Resize(329)          # 短边缩放到 329，bilinear（PIL 三角滤波），保持长宽比
 *   CenterCrop(288)      # 居中裁剪
 *   ToTensor()           # /255.0，HWC -> CHW，RGB
 *   Normalize(ImageNet)  # (x-mean)/std
 * </pre>
 *
 * <p>这里刻意复刻 PIL 的 <b>三角滤波 + 支撑域随缩放放大</b>（即带抗锯齿的降采样），
 * 而不是直接用 {@code Graphics2D} 的双线性：后者在缩小 10 倍以上时不做抗锯齿，
 * 会产生混叠，实测会让 top1 掉点。
 *
 * <p>尺寸推导也与 torchvision 一致：短边取目标值，长边 {@code int(size * long / short)}（截断），
 * 不是四舍五入。
 */
@Slf4j
@Component
public class DishImagePreprocessor {

    /** ImageNet 归一化参数，与训练侧完全一致 */
    private static final float[] MEAN = {0.485f, 0.456f, 0.406f};
    private static final float[] STD = {0.229f, 0.224f, 0.225f};

    /** 三角滤波（bilinear）的支撑半径 */
    private static final double FILTER_SUPPORT = 1.0;

    /**
     * 解码图片字节为 RGB 图像，并按 EXIF 方向摆正。
     *
     * <p>训练集是网图，基本无 EXIF 旋转；用户手机拍摄的照片大多带方向标记，
     * 这里纠正后与"人眼看到的朝向"一致，也与训练分布一致。
     */
    public BufferedImage decode(byte[] bytes) throws IOException {
        BufferedImage raw;
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            raw = ImageIO.read(in);
        }
        if (raw == null) {
            throw new IOException("无法解析该图片，请上传 JPG/PNG/WebP 格式");
        }
        int orientation = readOrientation(bytes);
        BufferedImage rgb = toRgb(raw);
        return applyOrientation(rgb, orientation);
    }

    private int readOrientation(byte[] bytes) {
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            Metadata metadata = ImageMetadataReader.readMetadata(in);
            ExifIFD0Directory dir = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            if (dir != null && dir.containsTag(ExifIFD0Directory.TAG_ORIENTATION)) {
                return dir.getInt(ExifIFD0Directory.TAG_ORIENTATION);
            }
        } catch (Exception e) {
            // 非 JPEG 或无 EXIF：按正常方向处理即可
            log.debug("读取 EXIF 方向失败，按原方向处理: {}", e.getMessage());
        }
        return 1;
    }

    private BufferedImage toRgb(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_INT_RGB) {
            return src;
        }
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return out;
    }

    /** EXIF Orientation 1~8 的纠正：显式像素映射，避免 AffineTransform 复合变换的方向歧义 */
    private BufferedImage applyOrientation(BufferedImage img, int orientation) {
        if (orientation <= 1 || orientation > 8) {
            return img;
        }
        int w = img.getWidth();
        int h = img.getHeight();
        boolean swap = orientation >= 5;
        int nw = swap ? h : w;
        int nh = swap ? w : h;

        int[] src = img.getRGB(0, 0, w, h, null, 0, w);
        int[] dst = new int[nw * nh];
        for (int y2 = 0; y2 < nh; y2++) {
            int rowBase = y2 * nw;
            for (int x2 = 0; x2 < nw; x2++) {
                int x;
                int y;
                switch (orientation) {
                    case 2 -> { x = w - 1 - x2; y = y2; }
                    case 3 -> { x = w - 1 - x2; y = h - 1 - y2; }
                    case 4 -> { x = x2; y = h - 1 - y2; }
                    case 5 -> { x = y2; y = x2; }
                    case 6 -> { x = y2; y = h - 1 - x2; }
                    case 7 -> { x = w - 1 - y2; y = h - 1 - x2; }
                    case 8 -> { x = w - 1 - y2; y = x2; }
                    default -> { x = x2; y = y2; }
                }
                dst[rowBase + x2] = src[y * w + x];
            }
        }
        BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
        out.setRGB(0, 0, nw, nh, dst, 0, nw);
        return out;
    }

    /**
     * 生成模型输入张量。
     *
     * @param img             已摆正的 RGB 图
     * @param resizeShortSide 短边目标值（训练为 329）
     * @param cropSize        中心裁剪边长（训练为 288）
     * @param hflip           是否水平翻转（TTA）
     * @return CHW 布局的 float 数组，长度 3*cropSize*cropSize
     */
    public float[] toTensor(BufferedImage img, int resizeShortSide, int cropSize, boolean hflip) {
        int w = img.getWidth();
        int h = img.getHeight();

        // 与 torchvision Resize(int) 一致：短边取目标值，长边截断取整
        int nw;
        int nh;
        if (w <= h) {
            nw = resizeShortSide;
            nh = Math.max(1, (int) ((double) resizeShortSide * h / w));
        } else {
            nh = resizeShortSide;
            nw = Math.max(1, (int) ((double) resizeShortSide * w / h));
        }

        // 水平重采样：逐行读取源图，避免整图 float 化占用过多内存
        int[] rowPixels = new int[w];
        float[][] hResampled = new float[h][];
        Coeffs cx = buildCoeffs(w, nw);
        for (int y = 0; y < h; y++) {
            img.getRGB(0, y, w, 1, rowPixels, 0, w);
            float[] out = new float[nw * 3];
            for (int ox = 0; ox < nw; ox++) {
                int start = cx.start[ox];
                float[] k = cx.weights[ox];
                float r = 0f;
                float g = 0f;
                float b = 0f;
                for (int i = 0; i < k.length; i++) {
                    int sx = start + i;
                    if (hflip) {
                        sx = w - 1 - sx;
                    }
                    int p = rowPixels[sx];
                    float kv = k[i];
                    r += ((p >> 16) & 0xFF) * kv;
                    g += ((p >> 8) & 0xFF) * kv;
                    b += (p & 0xFF) * kv;
                }
                out[ox * 3] = r;
                out[ox * 3 + 1] = g;
                out[ox * 3 + 2] = b;
            }
            hResampled[y] = out;
        }

        // 垂直重采样
        Coeffs cy = buildCoeffs(h, nh);
        // torchvision CenterCrop 用的是 Python round()（四舍六入五取偶），Math.rint 语义一致
        int left = (int) Math.rint((nw - cropSize) / 2.0);
        int top = (int) Math.rint((nh - cropSize) / 2.0);
        if (left < 0 || top < 0) {
            throw new IllegalArgumentException(
                    "缩放后尺寸不足以裁剪 " + cropSize + "：实际 " + nw + "x" + nh);
        }

        int plane = cropSize * cropSize;
        float[] tensor = new float[3 * plane];
        float[] acc = new float[nw * 3];
        for (int oy = 0; oy < nh; oy++) {
            int start = cy.start[oy];
            float[] k = cy.weights[oy];
            java.util.Arrays.fill(acc, 0f);
            for (int i = 0; i < k.length; i++) {
                float[] src = hResampled[start + i];
                float kv = k[i];
                for (int j = 0; j < acc.length; j++) {
                    acc[j] += src[j] * kv;
                }
            }
            if (oy >= top && oy < top + cropSize) {
                int orow = oy - top;
                for (int ox = 0; ox < cropSize; ox++) {
                    int sx = (left + ox) * 3;
                    int idx = orow * cropSize + ox;
                    tensor[idx] = (acc[sx] / 255f - MEAN[0]) / STD[0];
                    tensor[plane + idx] = (acc[sx + 1] / 255f - MEAN[1]) / STD[1];
                    tensor[2 * plane + idx] = (acc[sx + 2] / 255f - MEAN[2]) / STD[2];
                }
            }
        }
        return tensor;
    }

    /** 重采样系数：复刻 PIL ImagingResample（三角滤波 + 支撑域随缩放放大） */
    private Coeffs buildCoeffs(int inSize, int outSize) {
        double scale = (double) inSize / outSize;
        double filterScale = Math.max(scale, 1.0);
        double support = FILTER_SUPPORT * filterScale;

        int[] start = new int[outSize];
        float[][] weights = new float[outSize][];
        for (int ox = 0; ox < outSize; ox++) {
            double center = (ox + 0.5) * scale;
            int xmin = (int) (center - support + 0.5);
            if (xmin < 0) {
                xmin = 0;
            }
            int xmax = (int) (center + support + 0.5);
            if (xmax > inSize) {
                xmax = inSize;
            }
            int n = xmax - xmin;
            if (n <= 0) {
                xmin = Math.min(Math.max((int) center, 0), inSize - 1);
                n = 1;
            }
            float[] k = new float[n];
            double sum = 0;
            for (int i = 0; i < n; i++) {
                double d = ((i + xmin) - center + 0.5) / filterScale;
                double v = (d <= -1.0 || d >= 1.0) ? 0.0 : 1.0 - Math.abs(d);
                k[i] = (float) v;
                sum += v;
            }
            if (sum != 0) {
                for (int i = 0; i < n; i++) {
                    k[i] /= (float) sum;
                }
            }
            start[ox] = xmin;
            weights[ox] = k;
        }
        return new Coeffs(start, weights);
    }

    private static final class Coeffs {
        final int[] start;
        final float[][] weights;

        Coeffs(int[] start, float[][] weights) {
            this.start = start;
            this.weights = weights;
        }
    }
}
