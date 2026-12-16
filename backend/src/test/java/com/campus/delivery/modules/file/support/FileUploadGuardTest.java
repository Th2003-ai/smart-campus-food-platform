package com.campus.delivery.modules.file.support;

import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.config.FileStorageProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FileUploadGuard 单元测试：文件名净化、扩展名白名单、体积上限、Content-Type 与魔数校验。
 *
 * <p>安全校验属于「越界即拒绝」的逻辑，必须有明确的反例用例覆盖：
 * 可执行文件改名成图片、二进制冒充文本、路径穿越文件名、超大文件。
 */
class FileUploadGuardTest {

    @TempDir
    Path tempDir;

    private FileStorageProperties properties;
    private FileUploadGuard guard;

    @BeforeEach
    void setUp() {
        properties = new FileStorageProperties();
        guard = new FileUploadGuard(properties);
    }

    // ------------------------------------------------------------------
    // 文件名净化
    // ------------------------------------------------------------------

    @Test
    @DisplayName("文件名净化：去掉目录部分、控制字符、零宽字符与前导点")
    void sanitizeFileName_stripsDangerousParts() {
        assertThat(guard.sanitizeFileName("C:\\Users\\abc\\Desktop\\菜单.jpg")).isEqualTo("菜单.jpg");
        assertThat(guard.sanitizeFileName("../../etc/passwd.png")).isEqualTo("passwd.png");
        assertThat(guard.sanitizeFileName("a\r\nb.jpg")).isEqualTo("ab.jpg");
        // RTLO（U+202E）可把 exe 伪装成 jpg，必须清掉
        assertThat(guard.sanitizeFileName("照片\u202Etxt.exe")).isEqualTo("照片txt.exe");
        assertThat(guard.sanitizeFileName("  .hidden.png  ")).isEqualTo("hidden.png");
    }

    @Test
    @DisplayName("文件名超长：按「保留扩展名」截断")
    void sanitizeFileName_truncatesKeepingExtension() {
        String name = "a".repeat(300) + ".png";
        String sanitized = guard.sanitizeFileName(name);

        assertThat(sanitized).hasSize(properties.getMaxFileNameLength());
        assertThat(sanitized).endsWith(".png");
    }

    @Test
    @DisplayName("文件名为空或净化后为空：4014")
    void sanitizeFileName_rejectsBlank() {
        assertThatThrownBy(() -> guard.sanitizeFileName(null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("文件名不能为空");
        assertThatThrownBy(() -> guard.sanitizeFileName("..."))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode())
                        .isEqualTo(FileUploadGuard.CODE_NAME_INVALID));
    }

    // ------------------------------------------------------------------
    // 小文件：扩展名 / 体积 / MIME / 魔数
    // ------------------------------------------------------------------

    @Test
    @DisplayName("白名单内的真实 PNG：通过校验并返回净化后的文件名")
    void checkSmallFile_acceptsRealPng() {
        MockMultipartFile file = new MockMultipartFile("files", "封面.png", "image/png", pngHead());

        assertThat(guard.checkSmallFile(file)).isEqualTo("封面.png");
    }

    @Test
    @DisplayName("可执行文件：扩展名不在白名单，4011")
    void checkSmallFile_rejectsExe() {
        MockMultipartFile file = new MockMultipartFile("files", "virus.exe", "application/octet-stream",
                new byte[] {0x4D, 0x5A});

        assertThatThrownBy(() -> guard.checkSmallFile(file))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode())
                        .isEqualTo(FileUploadGuard.CODE_TYPE_NOT_ALLOWED));
    }

    @Test
    @DisplayName("exe 改名成 jpg：扩展名过了，魔数拦住，4012")
    void checkSmallFile_rejectsRenamedExecutable() {
        MockMultipartFile file = new MockMultipartFile("files", "头像.jpg", "image/jpeg",
                new byte[] {0x4D, 0x5A, (byte) 0x90, 0x00, 0x03});

        assertThatThrownBy(() -> guard.checkSmallFile(file))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("文件内容与扩展名 .jpg 不符")
                .satisfies(e -> assertThat(((BusinessException) e).getCode())
                        .isEqualTo(FileUploadGuard.CODE_CONTENT_MISMATCH));
    }

    @Test
    @DisplayName("声明 Content-Type 与扩展名不符：4012")
    void checkSmallFile_rejectsMimeMismatch() {
        MockMultipartFile file = new MockMultipartFile("files", "封面.png", "text/html", pngHead());

        assertThatThrownBy(() -> guard.checkSmallFile(file))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Content-Type");
    }

    @Test
    @DisplayName("通用二进制 Content-Type（分片/浏览器常见）：不作为拒绝依据")
    void checkSmallFile_allowsGenericMime() {
        MockMultipartFile file = new MockMultipartFile("files", "封面.png", "application/octet-stream", pngHead());

        assertThatCode(() -> guard.checkSmallFile(file)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("文本类：正常 UTF-8 文本通过，含 NUL 的二进制冒充 .txt 被拒")
    void checkSmallFile_textSniff() {
        MockMultipartFile ok = new MockMultipartFile("files", "note.md", "text/markdown",
                "# 标题\n正文".getBytes(StandardCharsets.UTF_8));
        assertThatCode(() -> guard.checkSmallFile(ok)).doesNotThrowAnyException();

        MockMultipartFile binary = new MockMultipartFile("files", "fake.txt", "text/plain",
                new byte[] {0x00, 0x01, 0x02, 0x03});
        assertThatThrownBy(() -> guard.checkSmallFile(binary))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不是文本");
    }

    @Test
    @DisplayName("超过单文件体积上限：4013")
    void checkSmallFile_rejectsTooLarge() {
        properties.setSmallFileMaxSize(DataSize.ofBytes(8));
        MockMultipartFile file = new MockMultipartFile("files", "封面.png", "image/png", pngHead());

        assertThatThrownBy(() -> guard.checkSmallFile(file))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("超过")
                .satisfies(e -> assertThat(((BusinessException) e).getCode())
                        .isEqualTo(FileUploadGuard.CODE_TOO_LARGE));
    }

    @Test
    @DisplayName("空文件：拒绝")
    void checkSmallFile_rejectsEmpty() {
        MockMultipartFile file = new MockMultipartFile("files", "empty.png", "image/png", new byte[0]);

        assertThatThrownBy(() -> guard.checkSmallFile(file))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("空文件");
    }

    // ------------------------------------------------------------------
    // 分片：初始化校验 + 第 0 片魔数
    // ------------------------------------------------------------------

    @Test
    @DisplayName("分片初始化：白名单外的 .bin 被拒，白名单内的 .zip 通过")
    void checkChunkedUpload_extensionWhitelist() {
        assertThat(guard.checkChunkedUpload("big-demo.zip", 50L * 1024 * 1024))
                .isEqualTo("big-demo.zip");

        assertThatThrownBy(() -> guard.checkChunkedUpload("big-demo.bin", 1024L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode())
                        .isEqualTo(FileUploadGuard.CODE_TYPE_NOT_ALLOWED));
    }

    @Test
    @DisplayName("分片初始化：整文件超过 max-upload-size 拒绝；大小为 0 也拒绝")
    void checkChunkedUpload_sizeLimit() {
        properties.setMaxUploadSize(DataSize.ofBytes(1024));

        assertThatThrownBy(() -> guard.checkChunkedUpload("a.pdf", 2048L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode())
                        .isEqualTo(FileUploadGuard.CODE_TOO_LARGE));

        assertThatThrownBy(() -> guard.checkChunkedUpload("a.pdf", 0L))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("第 0 片魔数校验：头部与扩展名不符即拒绝")
    void checkChunkZero_magic() throws IOException {
        Path zipPart = tempDir.resolve("000000.part");
        Files.write(zipPart, zipHead());
        assertThatCode(() -> guard.checkChunkZero("课程资料.zip", zipPart)).doesNotThrowAnyException();

        Path fakeJpg = tempDir.resolve("fake.jpg");
        Files.write(fakeJpg, zipHead());
        assertThatThrownBy(() -> guard.checkChunkZero("照片.jpg", fakeJpg))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode())
                        .isEqualTo(FileUploadGuard.CODE_CONTENT_MISMATCH));
    }

    @Test
    @DisplayName("合并后的最终文件再校验一次；关闭魔数开关则跳过")
    void checkStoredFile_canBeDisabled() throws IOException {
        Path merged = tempDir.resolve("merged");
        Files.write(merged, new byte[] {0x00, 0x01, 0x02});

        assertThatThrownBy(() -> guard.checkStoredFile(merged, "照片.png"))
                .isInstanceOf(BusinessException.class);

        properties.setMagicCheckEnabled(false);
        assertThatCode(() -> guard.checkStoredFile(merged, "照片.png")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("允许的类型全部具备魔数或文本判定，避免「白名单有但校验为空」的漏网")
    void whitelistEveryTypeHasRule() {
        List<String> textTypes = List.of("txt", "csv", "md");
        for (String ext : properties.getAllowedExtensions()) {
            assertThat(textTypes.contains(ext) || hasMagicRule(ext))
                    .as("扩展名 ." + ext + " 既没有魔数规则也不在文本类里")
                    .isTrue();
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private boolean hasMagicRule(String ext) {
        // 用一份「魔数必然匹配不上」的内容探测：能抛出 4012 说明存在规则；
        // 抛 4011/其他说明扩展名未登记（理论上已被白名单覆盖）
        try {
            MockMultipartFile file = new MockMultipartFile("f", "x." + ext, "application/octet-stream",
                    new byte[] {0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
            new FileUploadGuard(properties).checkSmallFile(file);
            return false;
        } catch (BusinessException e) {
            return e.getCode() == FileUploadGuard.CODE_CONTENT_MISMATCH;
        }
    }

    private static byte[] pngHead() {
        return new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52};
    }

    private static byte[] zipHead() {
        return new byte[] {0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00,
                0x08, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};
    }
}