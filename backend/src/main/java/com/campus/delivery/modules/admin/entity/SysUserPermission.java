package com.campus.delivery.modules.admin.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 用户个人权限覆盖（仿禅道「角色 + 个人」两层）。
 *
 * <p>最终权限 = 角色权限 + 个人 ALLOW - 个人 DENY，DENY 优先。
 * 只影响该用户，不影响同角色的其他用户。
 */
@Data
@TableName("sys_user_permission")
public class SysUserPermission implements Serializable {

    @TableId(value = "id", type = IdType.ASSIGN_UUID)
    private String id;

    /** sys_user.id */
    private String userId;

    /** 权限码，如 dish:write */
    private String permission;

    /** ALLOW 额外授权 / DENY 单独禁用 */
    private String effect;

    private LocalDateTime createTime;
}
