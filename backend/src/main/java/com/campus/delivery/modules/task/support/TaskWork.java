package com.campus.delivery.modules.task.support;

/**
 * 定时任务的业务逻辑入口。
 *
 * <p>参数 {@code force} 用于区分「自动触发」与「管理端手动触发」：
 * 手动触发时忽略任务开关，但同样走分布式锁与执行记录，避免管理端连点把任务跑重。
 */
@FunctionalInterface
public interface TaskWork {

    TaskResult execute(boolean force);
}