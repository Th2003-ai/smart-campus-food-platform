package com.campus.delivery.modules.admin.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.delivery.modules.admin.entity.SysUserRole;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SysUserRoleMapper extends BaseMapper<SysUserRole> {

    /** 某角色下的用户数（主角色或关联角色都算，去重、排除已删除） */
    @Select("SELECT COUNT(DISTINCT u.id) FROM sys_user u "
            + "LEFT JOIN sys_user_role r ON r.user_id = u.id "
            + "WHERE u.deleted = 0 AND (u.role = #{code} OR r.role_code = #{code})")
    long countUsersByRole(@Param("code") String code);
}
