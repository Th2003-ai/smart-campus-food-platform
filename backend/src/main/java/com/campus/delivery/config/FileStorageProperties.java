package com.campus.delivery.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.util.ArrayList;
import java.util.List;

/**
 * 文件存储与上传安全配置（对应 application.yml 的 {@code campus.file}）。
 *
 * <p>为什么单独抽一个配置类：安全校验的「白名单 / 大小上限」是运维需要现场调的参数
 * （例如临时允许 {@code heic}、某次活动放开到 200MB），写在 yml 里比写死在代码里
 * 更适合答辩时回答「换个业务要不要改代码」。
 *
 * <p>与 {@code spring.servlet.multipart.max-file-size} 的分工：
 * <ul>
 *   <li>Spring 的 multipart 限制在**解析阶段**生效，超限直接 413，连 Controller 都进不来；</li>
 *   <li>本类的 {@link #smallFileMaxSize} / {@link #maxUploadSize} 是**业务口径**的上限，
 *       用于「单个文件」与「分片上传的整文件」，两者互为兜底。</li>
 * </ul>
 */
@Data
@Component
@ConfigurationProperties(prefix = "campus.file")
public class FileStorageProperties {

    /** 存储方式：local 本地磁盘 / oss 对象存储（当前实现为 local） */
    private String storage = "local";

    /** 本地上传根目录 */
    private String localPath = "./uploads";

    /** 静态资源访问前缀 */
    private String urlPrefix = "/static";

    /**
     * 扩展名白名单（小写、不带点）。
     *
     * <p>只放业务真正需要的类型：图片、文档、压缩包、音视频。
     * 不放 {@code exe/js/html/svg} 这类可执行或可带脚本的类型。
     */
    private List<String> allowedExtensions = new ArrayList<>(List.of(
            "jpg", "jpeg", "png", "gif", "webp", "bmp",
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
            "txt", "csv", "md",
            "zip", "rar", "7z",
            "mp4", "webm",
            "mp3", "wav"));

    /** 小文件（批量上传）单个体积上限，默认 20MB，与 multipart 配置对齐 */
    private DataSize smallFileMaxSize = DataSize.ofMegabytes(20);

    /** 分片上传的「整文件」体积上限（单片仍受 multipart 20MB 限制），默认 2GB */
    private DataSize maxUploadSize = DataSize.ofGigabytes(2);

    /** 文件名最大长度；超长按「保留扩展名」的方式截断，避免脏数据撑爆列 */
    private int maxFileNameLength = 120;

    /** 是否开启魔数（文件头）校验：把 a.exe 改名成 a.jpg 也拦得住 */
    private boolean magicCheckEnabled = true;

    /** 是否校验客户端声明的 Content-Type 与扩展名是否一致（客户端可伪造，只作快速失败） */
    private boolean mimeCheckEnabled = true;
}