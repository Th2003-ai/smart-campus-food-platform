package com.campus.delivery.modules.ai.event;

import com.campus.delivery.common.config.SysConfigService;
import com.campus.delivery.modules.ai.service.ReviewAnalysisService;
import com.campus.delivery.modules.review.event.ReviewSubmittedEvent;
import com.campus.delivery.modules.review.service.ReviewService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 评价提交后自动触发 AI 分析（补的是此前被注释掉的那一行）。
 *
 * <p>原来的代码在 {@code ReviewService#submit} 里写的是：
 * <pre>
 *   // 标签提取与情感分析仍由 AI 模块异步处理（见 saveAiAnalysis）
 *   //   reviewAnalysisService.analyzeAsync(review.getId());
 * </pre>
 * 注释掉了 —— 于是学生提交评价后 {@code review_tag} 永远为空，
 * 商户端「评价分析报告」的标签云、好评点/吐槽点全是空数组，
 * 只有商户手动逐条点「重新分析」才有数据。
 *
 * <p>现在改成「事务提交后触发」，并且受 {@code ai.review.auto-analyze} 开关控制
 * （默认开）。关闭时把评价标记为「跳过」，避免重试任务反复捞出来。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewAnalysisTrigger {

    private final ReviewAnalysisService reviewAnalysisService;
    private final ReviewService reviewService;
    private final SysConfigService sysConfigService;

    /**
     * 事务提交后再触发，保证异步线程能读到这条评价。
     *
     * <p>这里只做「是否触发」的决策，真正的耗时逻辑交给 {@code @Async} 的
     * {@code analyzeAsync}（跨 Bean 调用才会走代理，所以不能在同一个类里自调用）。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onReviewSubmitted(ReviewSubmittedEvent event) {
        if (event == null || event.reviewId() == null) {
            return;
        }
        boolean autoAnalyze = sysConfigService.getBoolean("ai.review.auto-analyze", true);
        if (!autoAnalyze) {
            reviewService.markAiSkipped(event.reviewId(), "评价自动分析已关闭（ai.review.auto-analyze）");
            return;
        }
        log.info("评价已提交，触发 AI 分析: reviewId={}, shopId={}", event.reviewId(), event.shopId());
        reviewAnalysisService.analyzeAsync(event.reviewId());
    }
}