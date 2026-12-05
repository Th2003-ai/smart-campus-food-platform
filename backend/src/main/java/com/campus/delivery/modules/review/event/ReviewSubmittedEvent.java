package com.campus.delivery.modules.review.event;

/**
 * 评价提交流程内部事件。
 *
 * <p>为什么用事件而不是直接在 {@code ReviewService} 里调 AI 服务：
 * {@code ReviewAnalysisService} 本来就依赖 {@code ReviewService} 回写分析结果，
 * 反过来直接注入会形成循环依赖。发事件既解耦，也能配合
 * {@code @TransactionalEventListener(AFTER_COMMIT)} 保证「事务提交后才分析」——
 * 否则异步线程可能读不到刚插入、还没提交的评价。
 */
public record ReviewSubmittedEvent(String reviewId, String shopId) {
}