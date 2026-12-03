package com.campus.delivery.modules.log.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/** 操作日志（谁、什么时候、在哪个模块、做了什么、耗时多少）。 */
@Data
@TableName("operation_log")
public class OperationLog implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    private String userId;

    private String role;

    private String module;

    private String action;

    private String targetId;

    /** 入参与结果摘要（JSON），超长截断 */
    private String detail;

    private String ip;

    private Integer costMs;

    private LocalDateTime createTime;
}
