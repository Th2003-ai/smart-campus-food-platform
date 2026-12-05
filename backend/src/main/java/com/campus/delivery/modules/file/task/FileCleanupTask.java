package com.campus.delivery.modules.file.task;

import com.campus.delivery.modules.task.service.TaskRegistry;
import com.campus.delivery.modules.task.support.TaskResult;
import com.campus.delivery.modules.task.support.TaskRunner;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 分片上传残留清理。
 *
 * <p>填补的漏洞：{@code file_record} 里 status=0 表示「上传中」，一旦用户关掉页面、
 * 网络中断、或前端崩溃，这条记录和 {@code uploads/tmp/{fileId}} 下的分片会**永久残留**。
 * 之前只有「手动删除文件」才会清理，磁盘会随使用时间无限增长。
 *
 * <p>清理规则：
 * <ul>
 *   <li>{@code status=0 且 update_time 超过 24 小时} → 删分片记录、删主记录、删临时目录；</li>
 *   <li>临时目录里「数据库已不存在对应记录」且超过 24 小时的空目录/脏目录 → 一并删除。</li>
 * </ul>
 *
 * <p>为什么不直接调用 {@code FileService.delete}：本任务刻意只依赖 Mapper / JdbcTemplate，
 * 不改文件模块的业务代码，避免和其他人正在改的 FileService 产生冲突。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FileCleanupTask {

    public static final String TASK_NAME = "file-chunk-cleanup";
    private static final String TASK_TITLE = "分片上传残留清理";
    private static final String TASK_SCHEDULE = "每 1 小时";
    private static final String TASK_DESC = "清理超过 24 小时仍未完成的上传任务：删除 file_chunk 记录、file_record 记录"
            + "与 uploads/tmp 下的分片目录，避免磁盘被废弃分片占满。";

    /** 单次最多清理多少条上传任务 */
    private static final int LIMIT = 200;

    private final JdbcTemplate jdbcTemplate;
    private final TaskRunner taskRunner;
    private final TaskRegistry taskRegistry;

    @Value("${campus.file.local-path:./uploads}")
    private String uploadRoot;

    /** 多久没动静算残留（小时） */
    @Value("${campus.file.orphan-hours:24}")
    private int orphanHours;

    @PostConstruct
    public void register() {
        taskRegistry.register(TASK_NAME, TASK_TITLE, TASK_SCHEDULE, TASK_DESC, this::execute);
    }

    @Scheduled(fixedDelayString = "${campus.file.cleanup-scan-ms:3600000}",
            initialDelayString = "${campus.file.cleanup-initial-delay-ms:600000}")
    public void scheduledRun() {
        execute(false);
    }

    private TaskResult execute(boolean force) {
        return taskRunner.run(TASK_NAME, TASK_TITLE, force ? "MANUAL" : "CRON", force, this::cleanup);
    }

    private TaskResult cleanup() {
        int hours = orphanHours;
        List<String> abandoned;
        try {
            abandoned = jdbcTemplate.queryForList(
                    "SELECT id FROM file_record WHERE status = 0 "
                            + "AND update_time < DATE_SUB(NOW(), INTERVAL ? HOUR) LIMIT ?",
                    String.class, hours, LIMIT);
        } catch (Exception e) {
            log.error("查询残留上传任务失败: {}", e.getMessage());
            return TaskResult.empty("查询失败：" + e.getMessage());
        }

        int removed = 0;
        int fileRemoved = 0;
        for (String fileId : abandoned) {
            try {
                fileRemoved += jdbcTemplate.update("DELETE FROM file_chunk WHERE file_id = ?", fileId);
                jdbcTemplate.update("DELETE FROM file_record WHERE id = ?", fileId);
                deleteDirectory(tmpRoot().resolve(fileId));
                removed++;
            } catch (Exception e) {
                log.warn("清理残留上传任务失败: fileId={}, err={}", fileId, e.getMessage());
            }
        }

        // 第二轮：数据库里已经没有记录、但磁盘上还留着目录的情况（例如手工删库）
        int orphanDirs = cleanOrphanDirs(hours);

        String message = "清理上传任务 " + removed + " 条（分片记录 " + fileRemoved + " 条）"
                + "，清理孤儿目录 " + orphanDirs + " 个";
        return TaskResult.of(abandoned.size() + orphanDirs, removed + orphanDirs, message);
    }

    /** 扫描 uploads/tmp 下的目录：数据库没有对应上传记录且过期 → 删除 */
    private int cleanOrphanDirs(int hours) {
        Path tmp = tmpRoot();
        if (!Files.isDirectory(tmp)) {
            return 0;
        }
        Instant threshold = Instant.now().minus(hours, ChronoUnit.HOURS);
        int removed = 0;
        try (Stream<Path> stream = Files.list(tmp)) {
            List<Path> dirs = stream.filter(Files::isDirectory).toList();
            for (Path dir : dirs) {
                try {
                    String fileId = dir.getFileName().toString();
                    boolean exists = Boolean.TRUE.equals(jdbcTemplate.query(
                            "SELECT EXISTS(SELECT 1 FROM file_record WHERE id = ?)",
                            rs -> rs.next() && rs.getBoolean(1), fileId));
                    if (exists) {
                        continue;
                    }
                    if (Files.getLastModifiedTime(dir).toInstant().isAfter(threshold)) {
                        continue;
                    }
                    deleteDirectory(dir);
                    removed++;
                } catch (Exception e) {
                    log.debug("清理孤儿目录失败: dir={}, err={}", dir, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("扫描上传临时目录失败: {}", e.getMessage());
        }
        return removed;
    }

    private Path tmpRoot() {
        return Paths.get(uploadRoot).toAbsolutePath().normalize().resolve("tmp");
    }

    /** 递归删除目录；路径必须落在 tmp 根目录下，防止误删 */
    private void deleteDirectory(Path dir) {
        Path root = tmpRoot();
        Path normalized = dir.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            log.warn("拒绝删除不在上传临时目录下的路径: {}", normalized);
            return;
        }
        if (!Files.exists(normalized)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(normalized)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.debug("删除失败: path={}, err={}", p, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.debug("遍历目录失败: path={}, err={}", normalized, e.getMessage());
        }
    }
}