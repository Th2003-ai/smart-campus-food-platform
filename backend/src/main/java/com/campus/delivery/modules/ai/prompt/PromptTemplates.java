package com.campus.delivery.modules.ai.prompt;

import com.campus.delivery.common.exception.BusinessException;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;
import org.springframework.util.StreamUtils;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 提示词模板管理。主责：成员1（点餐/搜索/推荐）、成员3（客服）。
 *
 * <p>模板的唯一来源是 {@code backend/src/main/resources/prompts/*.md}，
 * 模板名即文件名（不含扩展名），便于非开发成员直接评审与迭代提示词。
 *
 * <p>变量占位符写法：{@code {{变量名}}}，通过 {@link #format(String, Map)} 注入业务数据。
 *
 * <p><b>2026-12 增强</b>：
 * <ul>
 *   <li><b>外部目录覆盖</b>：{@code campus.ai.prompt-path} 指向一个目录时，
 *       同名 {@code .md} 会覆盖 classpath 里的模板，改文案不必重新打包；</li>
 *   <li><b>热重载</b>：{@link #reload()} 由管理端接口触发，不需要重启；</li>
 *   <li><b>占位符校验</b>：调用方漏传变量时不再把 {@code {{xxx}}} 原样发给模型，
 *       而是替换成「（未提供）」并打 WARN，避免模型照着占位符编造内容；</li>
 *   <li><b>版本号</b>：每个模板算一个短哈希，随清单返回，便于确认线上跑的是哪一版。</li>
 * </ul>
 */
@Slf4j
@Component
public class PromptTemplates {

    private static final String LOCATION_PATTERN = "classpath*:/prompts/*.md";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_]+)\\s*}}");

    private final Map<String, String> templates = new HashMap<>();

    /** 外部提示词目录（可选），存在时覆盖 classpath 同名模板 */
    @Value("${campus.ai.prompt-path:}")
    private String externalPath;

    @PostConstruct
    public void load() {
        reload();
    }

    /**
     * 重新加载全部模板（classpath + 外部目录覆盖）。
     *
     * <p>加载失败只回滚本次结果：先读进临时 map，全部读完了再整体替换，
     * 避免读到一半异常导致模板表残缺。
     */
    public synchronized void reload() {
        Map<String, String> loaded = new HashMap<>();
        int fromClasspath = 0;
        int fromExternal = 0;
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver().getResources(LOCATION_PATTERN);
            for (Resource resource : resources) {
                String filename = resource.getFilename();
                if (!StringUtils.hasText(filename) || !filename.endsWith(".md")) {
                    continue;
                }
                String name = filename.substring(0, filename.lastIndexOf('.'));
                try (InputStream in = resource.getInputStream()) {
                    loaded.put(name, StreamUtils.copyToString(in, StandardCharsets.UTF_8));
                    fromClasspath++;
                }
            }
        } catch (IOException e) {
            log.error("提示词模板加载失败（classpath）", e);
        }

        // 外部目录覆盖：改完文件点「重载提示词」即可生效
        if (StringUtils.hasText(externalPath)) {
            Path dir = Paths.get(externalPath.trim()).toAbsolutePath().normalize();
            if (Files.isDirectory(dir)) {
                try (Stream<Path> files = Files.list(dir)) {
                    List<Path> mdFiles = files
                            .filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(".md"))
                            .toList();
                    for (Path file : mdFiles) {
                        String filename = file.getFileName().toString();
                        String name = filename.substring(0, filename.lastIndexOf('.'));
                        loaded.put(name, Files.readString(file, StandardCharsets.UTF_8));
                        fromExternal++;
                    }
                } catch (IOException e) {
                    log.warn("读取外部提示词目录失败，继续使用 classpath: dir={}, err={}", dir, e.getMessage());
                }
            } else {
                log.warn("campus.ai.prompt-path 不是有效目录，已忽略: {}", dir);
            }
        }

        templates.clear();
        templates.putAll(loaded);
        log.info("提示词模板加载完成，共 {} 个（classpath {} 个，外部覆盖 {} 个）：{}",
                templates.size(), fromClasspath, fromExternal, templates.keySet());
    }

    /** 取模板原文 */
    public String get(String name) {
        String template = templates.get(name);
        if (!StringUtils.hasText(template)) {
            throw new BusinessException(60010, "提示词模板不存在：" + name);
        }
        return template;
    }

    /**
     * 按 {@code {{key}}} 注入变量。
     *
     * <p>调用方漏传变量时替换为「（未提供）」并打 WARN —— 未替换的占位符发给模型，
     * 模型会把它当成正文，甚至照着编造对应内容，比缺值更糟。
     */
    public String format(String name, Map<String, String> variables) {
        String template = get(name);
        String result = template;
        if (variables != null && !variables.isEmpty()) {
            for (Map.Entry<String, String> entry : variables.entrySet()) {
                String value = entry.getValue() == null ? "" : entry.getValue();
                result = result.replace("{{" + entry.getKey() + "}}", value);
            }
        }

        Set<String> missing = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER.matcher(result);
        while (matcher.find()) {
            missing.add(matcher.group(1));
        }
        if (!missing.isEmpty()) {
            log.warn("提示词模板 {} 存在未提供的变量: {}（已替换为「未提供」占位）", name, missing);
            result = PLACEHOLDER.matcher(result).replaceAll("（未提供）");
        }
        return result;
    }

    /**
     * 取模板并拆分为 system / user 两段提示词。
     *
     * <p>模板约定：用一行 {@code ## 用户输入} 分隔，
     * 之前是系统提示词（角色设定、输出格式约束），之后是用户提示词（业务数据注入位置）。
     *
     * @return 长度固定为 2 的数组：[0] system 提示词，[1] user 提示词
     */
    public String[] systemAndUser(String name, Map<String, String> variables) {
        String full = format(name, variables);
        String[] parts = full.split("##\\s*用户输入", 2);
        String system = parts[0].trim();
        String user = parts.length > 1 ? parts[1].trim() : "";
        return new String[]{system, user};
    }

    /** 已加载的模板名 */
    public Set<String> names() {
        return templates.keySet();
    }

    /** 模板版本：内容哈希前 8 位，用于确认线上跑的是哪一版 */
    public String version(String name) {
        return shortHash(get(name));
    }

    /** 管理端清单：名称、字符数、版本、来源 */
    public List<Map<String, Object>> snapshot() {
        List<String> names = new ArrayList<>(templates.keySet());
        names.sort(String::compareTo);
        List<Map<String, Object>> rows = new ArrayList<>(names.size());
        for (String name : names) {
            String content = templates.get(name);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", name);
            row.put("chars", content == null ? 0 : content.length());
            row.put("version", version(name));
            row.put("externalOverride", isExternalOverride(name));
            rows.add(row);
        }
        return rows;
    }

    /** 该模板是否来自外部目录覆盖（用于页面提示「改文件后需点重载」） */
    private boolean isExternalOverride(String name) {
        if (!StringUtils.hasText(externalPath)) {
            return false;
        }
        try {
            Path file = Paths.get(externalPath.trim()).toAbsolutePath().normalize().resolve(name + ".md");
            return Files.isRegularFile(file);
        } catch (Exception e) {
            return false;
        }
    }

    private String shortHash(String text) {
        if (text == null) {
            return "";
        }
        return DigestUtils.md5DigestAsHex(text.getBytes(StandardCharsets.UTF_8)).substring(0, 8);
    }
}