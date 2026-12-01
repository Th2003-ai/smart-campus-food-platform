package com.campus.delivery.modules.admin.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 用户-角色关联（多对多）。
 *
 * <p>一个用户可以拥有多个角色，权限取所有角色的并集；
 * {@code primaryFlag=1} 的角色决定登录进入哪个端（portal）。
 */
@Data
@TableName("sys_user_role")
public class SysUserRole implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    private String userId;

    private String roleCode;

    /** 1 主角色（决定登录端） */
    private Integer primaryFlag;

    private LocalDateTime createTime;
}
