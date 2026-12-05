package com.campus.delivery.modules.task.support;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次定时任务的执行结果。
 *
 * <p>字段刻意保持极简：{@code scanned} 表示「扫到了多少」、{@code affected} 表示「实际改了多少」。
 * 这两个数字是判断任务是否真的在工作、以及积压是否在变多的唯一依据，
 * 也直接展示在管理端「任务中心」里。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TaskResult {

    /** 扫描/检查的记录数 */
    private int scanned;

    /** 实际处理（取消、清理、写入）的记录数 */
    private int affected;

    /** 给人看的执行摘要（成功时写入 task_run_log.message） */
    private String message;

    public static TaskResult of(int scanned, int affected, String message) {
        return new TaskResult(scanned, affected, message);
    }

    public static TaskResult of(int scanned, int affected) {
        return new TaskResult(scanned, affected, null);
    }

    /** 任务什么也没做（功能关闭、无数据） */
    public static TaskResult empty(String message) {
        return new TaskResult(0, 0, message);
    }

    /** 转成接口返回结构，保持与旧版 sweep 接口字段兼容 */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("scanned", scanned);
        map.put("affected", affected);
        map.put("message", message);
        return map;
    }
}