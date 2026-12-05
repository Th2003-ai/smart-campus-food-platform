package com.campus.delivery.modules.review.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 评价表。主责：成员2。
 *
 * <p>{@code aiTags} 与 {@code sentiment} 由 AI 模块（成员1/成员2）在评价提交后异步写入，
 * 并记录 {@code aiModelVersion} 与 {@code aiAnalyzeTime}，保证 AI 结果可追溯。
 */
@Data
@TableName("review")
public class Review implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    private String orderId;

    private String userId;

    private String shopId;

    private String riderId;

    /** 口味评分 1-5 */
    private Integer tasteScore;

    /** 商家服务评分 1-5 */
    private Integer serviceScore;

    /** 配送评分 1-5 */
    private Integer deliveryScore;

    private String content;

    /** 0否 1是 */
    private Integer isAnonymous;

    /** AI 提取的标签，逗号分隔 */
    private String aiTags;

    /** 0差评 1中评 2好评 */
    private Integer sentiment;

    private String aiModelVersion;

    private LocalDateTime aiAnalyzeTime;

    /**
     * AI 分析状态：0 待分析 / 1 成功 / 2 失败待重试 / 3 跳过（无文字内容或能力未启用）。
     *
     * <p>为什么要这个字段：之前分析失败只打一行日志，既不知道哪些评价没分析，
     * 也无法做「失败重试」。有了状态，重试任务只捞 {@code ai_status = 2} 的记录，
     * 管理端也能统计 AI 分析覆盖率。
     */
    private Integer aiStatus;

    /** 失败原因（截断到 255，便于运维直接看） */
    private String aiError;

    /** 已重试次数（超过上限不再自动重试，避免反复烧 Token） */
    private Integer aiRetryCount;

    private String merchantReply;

    private LocalDateTime replyTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /**
     * 评价图片地址列表（非数据库字段）。
     *
     * <p>由 {@code ReviewService} 在查询后按 {@code review_image} 批量拼装，
     * 避免每条评价单独查一次图片（N+1）。
     */
    @TableField(exist = false)
    private List<String> images;
}
