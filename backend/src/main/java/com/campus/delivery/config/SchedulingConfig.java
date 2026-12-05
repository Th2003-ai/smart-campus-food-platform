package com.campus.delivery.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 定时任务与异步执行器配置。
 *
 * <p>为什么必须显式配置：
 * <ul>
 *   <li>{@code @Scheduled} 默认使用**单线程**调度器。项目里已经有多个定时任务
 *       （超时扫描、对账、评价重试、文件清理……），单线程会让它们互相排队，
 *       一个慢任务就把后面所有任务延后；</li>
 *   <li>{@code @Async} 默认走 Spring Boot 自动配置的任务执行器，队列无界（Integer.MAX_VALUE），
 *       任务堆积时不会拒绝、只会把内存撑大。这里换成有界队列 + CallerRuns 兜底。</li>
 * </ul>
 *
 * <p>线程数刻意不大：定时任务都是低频批处理，4 个调度线程足够，
 * 真正耗时的部分（AI 调用）走 {@code campus-async-} 线程池。
 */
@Slf4j
@Configuration
public class SchedulingConfig {

    /**
     * 定时任务调度线程池。
     *
     * <p>Bean 名必须是 {@code taskScheduler}（或用该类型唯一 Bean），
     * {@code @EnableScheduling} 才会用它替换默认的单线程调度器。
     */
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("campus-sched-");
        scheduler.setDaemon(true);
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(10);
        // 任务内部已用 TaskRunner 吞掉异常；这里再兜一层，避免线程直接死掉
        scheduler.setErrorHandler(t -> log.error("定时任务执行异常", t));
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    /**
     * {@code @Async} 与流式 AI 用的业务线程池。
     *
     * <p>核心线程 8：足以支撑「AI 评价分析 + 若干 SSE 流」并发；
     * 队列 200 是有界队列，满了走 CallerRunsPolicy —— 宁可让调用线程自己跑（变慢但不丢任务），
     * 也不要无界队列把内存吃光。
     */
    @Bean(name = "applicationTaskExecutor")
    public ThreadPoolTaskExecutor applicationTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(200);
        executor.setKeepAliveSeconds(60);
        executor.setThreadNamePrefix("campus-async-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        return executor;
    }
}