package com.campus.delivery.modules.log.dto;

import lombok.Data;

import java.io.Serializable;

/**
 * 操作日志列表/详情视图。
 *
 * <p>不直接返回实体，额外把 detail JSON 中解析出的操作账号、成败、异常信息摊平，
 * 方便管理端表格直接展示。
 */
@Data
public class OperationLogView implements Serializable {

    private String id;

    private String userId;

    /** 操作账号（记录日志时的快照，用户改名后仍可追溯） */
    private String username;

    private String role;

    private String module;

    private String action;

    private String targetId;

    /** 请求地址 */
    private String uri;

    private String ip;

    private Integer costMs;

    /** yyyy-MM-dd HH:mm:ss */
    private String createTime;

    /** 是否成功 */
    private Boolean success;

    /** 失败原因，成功时为 null */
    private String errorMessage;

    /** 原始明细 JSON */
    private String detail;
}
