package com.campus.delivery.modules.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.campus.delivery.common.crypto.EncryptedStringTypeHandler;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 用户收货地址。主责：成员1。
 *
 * <p>receiver / phone / detail 三个敏感字段通过 TypeHandler 做 AES-GCM 入库加密，
 * 接口返回时自动解密。
 */
@Data
@TableName(value = "user_address", autoResultMap = true)
public class UserAddress implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    private String userId;

    @TableField(typeHandler = EncryptedStringTypeHandler.class)
    private String receiver;

    @TableField(typeHandler = EncryptedStringTypeHandler.class)
    private String phone;

    private String campusArea;

    private String building;

    @TableField(typeHandler = EncryptedStringTypeHandler.class)
    private String detail;

    /** 0否 1是 */
    private Integer isDefault;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
