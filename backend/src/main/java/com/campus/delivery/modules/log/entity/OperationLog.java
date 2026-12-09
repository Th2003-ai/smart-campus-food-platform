package com.campus.delivery.modules.log.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 操作日志。对应数据库 operation_log 表。
 *
 * <p>由 {@code OperationLogAspect} 在写接口执行前后自动采集，
 * 业务代码不需要手动埋点。
 */
@Data
@TableName("operation_log")
public class OperationLog implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    /** 操作人ID，未登录场景（如登录失败）为空 */
    private String userId;

    /** 操作人角色：STUDENT / MERCHANT / RIDER / ADMIN */
    private String role;

    /** 模块：控制器类名去掉 Controller 后缀并转小写 */
    private String module;

    /** 操作描述 */
    private String action;

    /** 操作对象ID，取第一个 @PathVariable */
    private String targetId;

    /** 操作明细 JSON：账号、请求地址、参数、traceId、成功与否、异常信息 */
    private String detail;

    private String ip;

    /** 耗时（毫秒） */
    private Integer costMs;

    private LocalDateTime createTime;
}
