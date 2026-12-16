package com.campus.delivery.modules.file.support;

import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.config.FileStorageProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * 上传文件安全校验（对应《安全策略》第 (3) 条：文件类型 / 内容校验）。
 *
 * <p>此前 {@code FileService.saveSmallFile()} 只依赖 {@code application.yml} 的
 * {@code spring.servlet.multipart.max-file-size: 20MB}——那只限制「多大」，
 * 不限制「是什么」。任意 {@code .jsp/.exe/.html} 都能传上来，属于典型文件上传漏洞。
 *
 * <p>本类补三道关，全部在**落盘之前**执行：
 * <ol>
 *   <li><b>文件名净化</b>：去掉路径分隔符、控制字符、Unicode 双向控制符（RTLO 可伪造扩展名），
 *       超长按「保留扩展名」截断；</li>
 *   <li><b>扩展名白名单</b>：不在 {@code campus.file.allowed-extensions} 里的直接拒绝；</li>
 *   <li><b>魔数（文件头）校验</b>：读前 16 字节比对真实类型，把 {@code shell.exe} 改名为
 *       {@code shell.jpg} 会在这一步被拦住；同时校验客户端声明的 Content-Type 是否自相矛盾。</li>
 * </ol>
 *
 * <p>为什么不引入 Apache Tika：只为 20 多种固定类型，Tika 会带进几十 MB 依赖和一堆解析器
 * （解析本身反而是攻击面）。读 16 字节比对一个 map 即可，零依赖。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FileUploadGuard {

    /** 扩展名不在白名单 */
    public static final int CODE_TYPE_NOT_ALLOWED = 4011;
    /** 文件头 / 声明的 Content-Type 与扩展名不符 */
    public static final int CODE_CONTENT_MISMATCH = 4012;
    /** 超过业务规定的体积上限 */
    public static final int CODE_TOO_LARGE = 4013;
    /** 文件名为空或净化后不可用 */
    public static final int CODE_NAME_INVALID = 4014;

    /** 只读文件头前 16 字节，足够覆盖下列所有格式的特征 */
    private static final int HEAD_LEN = 16;

    /**
     * 控制字符 + 零宽字符 + 双向控制符：文件名里出现这些字符不是正常业务，
     * 要么是想在日志里换行注入，要么是想用 RTLO（U+202E）把 {@code exe} 伪装成 {@code jpg}。
     */
    private static final Pattern ILLEGAL_NAME_CHARS =
            Pattern.compile("[\\p{Cntrl}\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF]");

    /** 纯文本类扩展名没有固定魔数，改用「前 16 字节里不能有 NUL / 二进制控制符」判定 */
    private static final Set<String> TEXT_EXTENSIONS = Set.of("txt", "csv", "md");

    private final FileStorageProperties properties;

    // ==================================================================
    // 1) 文件名净化
    // ==================================================================

    /**
     * 净化客户端传来的文件名（可能带路径、控制字符、超长）。
     *
     * <p>注意：文件在磁盘上是按 MD5 命名的（内容寻址），文件名只入库、只用于展示与
     * 下载时的 {@code Content-Disposition}，所以净化目标不是防目录穿越，
     * 而是防「脏数据入库 + 响应头/日志注入 + 伪装扩展名」。
     */
    public String sanitizeFileName(String raw) {
        if (raw == null) {
            throw new BusinessException(CODE_NAME_INVALID, "文件名不能为空");
        }
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = ILLEGAL_NAME_CHARS.matcher(name).replaceAll("").trim();
        // 去掉开头的点：既排除隐藏文件，也顺带消化 "../" 这类残留
        while (name.startsWith(".")) {
            name = name.substring(1);
        }
        if (!StringUtils.hasText(name)) {
            throw new BusinessException(CODE_NAME_INVALID, "文件名不能为空或只含非法字符");
        }
        int max = Math.max(properties.getMaxFileNameLength(), 16);
        if (name.length() > max) {
            String ext = extensionOf(name);
            int keep = ext.isEmpty() ? max : Math.max(max - ext.length() - 1, 1);
            name = name.substring(0, keep) + (ext.isEmpty() ? "" : "." + ext);
        }
        return name;
    }

    // ==================================================================
    // 2) 分片上传：初始化时校验扩展名与整文件大小
    // ==================================================================

    /** @return 净化后的文件名，供入库使用 */
    public String checkChunkedUpload(String rawFileName, Long totalSize) {
        String name = sanitizeFileName(rawFileName);
        if (totalSize == null || totalSize <= 0) {
            throw new BusinessException(CODE_NAME_INVALID, "文件大小非法，无法开始上传");
        }
        long limit = properties.getMaxUploadSize().toBytes();
        if (totalSize > limit) {
            throw new BusinessException(CODE_TOO_LARGE,
                    "文件过大：上限 " + human(limit) + "，当前 " + human(totalSize));
        }
        requireAllowedExtension(name);
        return name;
    }

    /**
     * 第 0 片带文件头，落盘后立刻做魔数校验（分片内容与扩展名不匹配就删片重传）。
     */
    public void checkChunkZero(String fileName, Path part) {
        if (!properties.isMagicCheckEnabled()) {
            return;
        }
        String ext = extensionOf(fileName);
        if (ext.isEmpty()) {
            return; // init 阶段已拦
        }
        checkMagic(readHead(part), ext);
    }

    // ==================================================================
    // 3) 小文件：扩展名 + 体积 + Content-Type + 魔数，一次校验完
    // ==================================================================

    /** @return 净化后的文件名，供入库使用 */
    public String checkSmallFile(MultipartFile file) {
        String name = sanitizeFileName(file.getOriginalFilename());
        long size = file.getSize();
        if (size <= 0) {
            throw new BusinessException(CODE_NAME_INVALID, "空文件不能上传");
        }
        long limit = properties.getSmallFileMaxSize().toBytes();
        if (size > limit) {
            throw new BusinessException(CODE_TOO_LARGE,
                    "单个文件超过 " + human(limit) + " 上限（当前 " + human(size) + "）");
        }
        String ext = requireAllowedExtension(name);
        if (properties.isMimeCheckEnabled()) {
            checkMime(ext, file.getContentType());
        }
        if (properties.isMagicCheckEnabled()) {
            checkMagic(readHead(file), ext);
        }
        return name;
    }

    /** 合并完成后对最终文件再校验一次（防止合并前老数据/异常分片绕过） */
    public void checkStoredFile(Path file, String fileName) {
        if (!properties.isMagicCheckEnabled()) {
            return;
        }
        String ext = extensionOf(fileName);
        if (ext.isEmpty()) {
            return;
        }
        checkMagic(readHead(file), ext);
    }

    // ==================================================================
    // 内部：扩展名 / MIME / 魔数
    // ==================================================================

    private String requireAllowedExtension(String fileName) {
        String ext = extensionOf(fileName);
        if (ext.isEmpty()) {
            throw new BusinessException(CODE_TYPE_NOT_ALLOWED, "文件缺少扩展名，无法判断类型：" + fileName);
        }
        Set<String> allowed = allowedExtensionSet();
        if (!allowed.contains(ext)) {
            throw new BusinessException(CODE_TYPE_NOT_ALLOWED,
                    "不支持的文件类型 ." + ext + "；允许：" + String.join("/", allowed));
        }
        return ext;
    }

    private Set<String> allowedExtensionSet() {
        Set<String> allowed = new TreeSet<>();
        for (String ext : properties.getAllowedExtensions()) {
            if (StringUtils.hasText(ext)) {
                allowed.add(ext.trim().toLowerCase(Locale.ROOT));
            }
        }
        return allowed;
    }

    private void checkMime(String ext, String declared) {
        if (!StringUtils.hasText(declared)) {
            return;
        }
        String mime = declared.toLowerCase(Locale.ROOT).split(";")[0].trim();
        // 浏览器/分片请求常用通用二进制类型，此时无法据此判断，交给魔数校验
        if (mime.isEmpty() || "application/octet-stream".equals(mime) || "binary/octet-stream".equals(mime)) {
            return;
        }
        Set<String> allowed = MIME_BY_EXT.getOrDefault(ext, Set.of());
        if (allowed.isEmpty()) {
            return;
        }
        if (!allowed.contains(mime)) {
            throw new BusinessException(CODE_CONTENT_MISMATCH,
                    "Content-Type（" + mime + "）与扩展名 ." + ext + " 不符");
        }
    }

    private void checkMagic(byte[] head, String ext) {
        List<Magic> magics = MAGIC_BY_EXT.get(ext);
        if (magics != null) {
            for (Magic magic : magics) {
                if (magic.matches(head)) {
                    return;
                }
            }
            throw new BusinessException(CODE_CONTENT_MISMATCH,
                    "文件内容与扩展名 ." + ext + " 不符（文件头校验未通过，可能被改名）");
        }
        if (TEXT_EXTENSIONS.contains(ext) && !looksLikeText(head)) {
            throw new BusinessException(CODE_CONTENT_MISMATCH,
                    "文件内容不是文本，与扩展名 ." + ext + " 不符");
        }
    }

    private byte[] readHead(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            return in.readNBytes(HEAD_LEN);
        } catch (IOException e) {
            throw new BusinessException(500, "读取上传文件失败：" + e.getMessage());
        }
    }

    private byte[] readHead(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return in.readNBytes(HEAD_LEN);
        } catch (IOException e) {
            throw new BusinessException(500, "读取文件头失败：" + e.getMessage());
        }
    }

    private static boolean looksLikeText(byte[] head) {
        if (head.length == 0) {
            return true;
        }
        for (byte b : head) {
            int v = b & 0xFF;
            if (v == 0) {
                return false;
            }
            if (v < 0x20 && v != '\t' && v != '\n' && v != '\r') {
                return false;
            }
        }
        return true;
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String human(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1fGB", bytes / 1024.0 / 1024 / 1024);
        }
        if (bytes >= 1024L * 1024) {
            return String.format(Locale.ROOT, "%.1fMB", bytes / 1024.0 / 1024);
        }
        return String.format(Locale.ROOT, "%.1fKB", bytes / 1024.0);
    }

    // ==================================================================
    // 魔数表：offset + 期望字节，多个条件为「与」关系
    // ==================================================================

    private record Part(int offset, byte[] bytes) {
    }

    private record Magic(List<Part> parts) {

        boolean matches(byte[] head) {
            for (Part part : parts) {
                int end = part.offset() + part.bytes().length;
                if (head.length < end) {
                    return false;
                }
                for (int i = 0; i < part.bytes().length; i++) {
                    if (head[part.offset() + i] != part.bytes()[i]) {
                        return false;
                    }
                }
            }
            return !parts.isEmpty();
        }
    }

    /** 单个条件：从偏移 0 开始 */
    private static Magic at(int offset, int... values) {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            bytes[i] = (byte) values[i];
        }
        return new Magic(List.of(new Part(offset, bytes)));
    }

    /** 单个条件：ASCII 字符串 */
    private static Magic ascii(String text) {
        int[] values = text.chars().toArray();
        return at(0, values);
    }

    /** 多个条件取「与」（如 RIFF + WEBP） */
    private static Magic all(Magic... magics) {
        List<Part> parts = new ArrayList<>();
        for (Magic magic : magics) {
            parts.addAll(magic.parts());
        }
        return new Magic(parts);
    }

    private static final Map<String, List<Magic>> MAGIC_BY_EXT = Map.ofEntries(
            Map.entry("jpg", List.of(at(0, 0xFF, 0xD8, 0xFF))),
            Map.entry("jpeg", List.of(at(0, 0xFF, 0xD8, 0xFF))),
            Map.entry("png", List.of(at(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))),
            Map.entry("gif", List.of(ascii("GIF8"))),
            Map.entry("webp", List.of(all(ascii("RIFF"), at(8, 0x57, 0x45, 0x42, 0x50)))),
            Map.entry("bmp", List.of(ascii("BM"))),
            Map.entry("pdf", List.of(ascii("%PDF"))),
            Map.entry("zip", List.of(ascii("PK\u0003\u0004"), ascii("PK\u0005\u0006"))),
            Map.entry("docx", List.of(ascii("PK\u0003\u0004"), ascii("PK\u0005\u0006"))),
            Map.entry("xlsx", List.of(ascii("PK\u0003\u0004"), ascii("PK\u0005\u0006"))),
            Map.entry("pptx", List.of(ascii("PK\u0003\u0004"), ascii("PK\u0005\u0006"))),
            Map.entry("doc", List.of(at(0, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1))),
            Map.entry("xls", List.of(at(0, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1))),
            Map.entry("ppt", List.of(at(0, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1))),
            Map.entry("rar", List.of(ascii("Rar!"))),
            Map.entry("7z", List.of(at(0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C))),
            Map.entry("mp4", List.of(at(4, 0x66, 0x74, 0x79, 0x70))),
            Map.entry("webm", List.of(at(0, 0x1A, 0x45, 0xDF, 0xA3))),
            Map.entry("mp3", List.of(ascii("ID3"), at(0, 0xFF, 0xFB), at(0, 0xFF, 0xF3), at(0, 0xFF, 0xF2))),
            Map.entry("wav", List.of(all(ascii("RIFF"), at(8, 0x57, 0x41, 0x56, 0x45)))));

    private static final Map<String, Set<String>> MIME_BY_EXT = Map.ofEntries(
            Map.entry("jpg", Set.of("image/jpeg", "image/jpg", "image/pjpeg")),
            Map.entry("jpeg", Set.of("image/jpeg", "image/jpg", "image/pjpeg")),
            Map.entry("png", Set.of("image/png", "image/x-png")),
            Map.entry("gif", Set.of("image/gif")),
            Map.entry("webp", Set.of("image/webp")),
            Map.entry("bmp", Set.of("image/bmp", "image/x-ms-bmp")),
            Map.entry("pdf", Set.of("application/pdf")),
            Map.entry("zip", Set.of("application/zip", "application/x-zip-compressed", "multipart/x-zip")),
            Map.entry("rar", Set.of("application/vnd.rar", "application/x-rar-compressed", "application/x-rar")),
            Map.entry("7z", Set.of("application/x-7z-compressed")),
            Map.entry("doc", Set.of("application/msword")),
            Map.entry("docx", Set.of("application/vnd.openxmlformats-officedocument.wordprocessingml.document")),
            Map.entry("xls", Set.of("application/vnd.ms-excel")),
            Map.entry("xlsx", Set.of("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")),
            Map.entry("ppt", Set.of("application/vnd.ms-powerpoint")),
            Map.entry("pptx", Set.of("application/vnd.openxmlformats-officedocument.presentationml.presentation")),
            Map.entry("txt", Set.of("text/plain")),
            Map.entry("csv", Set.of("text/csv", "text/plain", "application/csv", "application/vnd.ms-excel")),
            Map.entry("md", Set.of("text/markdown", "text/plain", "text/x-markdown")),
            Map.entry("mp4", Set.of("video/mp4", "application/mp4")),
            Map.entry("webm", Set.of("video/webm", "audio/webm")),
            Map.entry("mp3", Set.of("audio/mpeg", "audio/mp3")),
            Map.entry("wav", Set.of("audio/wav", "audio/x-wav", "audio/wave")));
}