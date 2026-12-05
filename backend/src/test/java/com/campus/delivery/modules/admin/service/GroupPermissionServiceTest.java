package com.campus.delivery.modules.admin.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.campus.delivery.modules.admin.entity.SysGroup;
import com.campus.delivery.modules.admin.entity.SysGroupPriv;
import com.campus.delivery.modules.admin.entity.SysGroupUser;
import com.campus.delivery.modules.admin.mapper.SysGroupMapper;
import com.campus.delivery.modules.admin.mapper.SysGroupPrivMapper;
import com.campus.delivery.modules.admin.mapper.SysGroupUserMapper;
import com.campus.delivery.modules.user.entity.SysUser;
import com.campus.delivery.modules.user.mapper.SysUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 用户组权限计算的核心用例。
 *
 * <p>重点覆盖「账号没挂组」这个坑：权限模型是默认拒绝，若没有兜底，
 * 这类账号能登录但每个接口都 403。
 */
class GroupPermissionServiceTest {

    private SysGroupMapper groupMapper;
    private SysGroupUserMapper groupUserMapper;
    private SysGroupPrivMapper groupPrivMapper;
    private SysUserMapper sysUserMapper;
    private GroupPermissionService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        groupMapper = Mockito.mock(SysGroupMapper.class);
        groupUserMapper = Mockito.mock(SysGroupUserMapper.class);
        groupPrivMapper = Mockito.mock(SysGroupPrivMapper.class);
        sysUserMapper = Mockito.mock(SysUserMapper.class);
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = Mockito.mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(any())).thenReturn(null);   // 缓存未命中，强制走数据库
        service = new GroupPermissionService(groupMapper, groupUserMapper, groupPrivMapper,
                sysUserMapper, redis);
    }

    private static SysGroup group(String id, String code) {
        SysGroup g = new SysGroup();
        g.setId(id);
        g.setCode(code);
        return g;
    }

    private static SysGroupUser link(String groupId, String userId) {
        SysGroupUser row = new SysGroupUser();
        row.setGroupId(groupId);
        row.setUserId(userId);
        return row;
    }

    private static SysGroupPriv priv(String module, String method) {
        SysGroupPriv p = new SysGroupPriv();
        p.setModule(module);
        p.setMethod(method);
        return p;
    }

    private static SysUser user(String id, String role) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setRole(role);
        return u;
    }

    @Test
    @DisplayName("账号已挂组：按组的权限走，不触发角色兜底")
    void usesGroupsWhenLinked() {
        when(groupUserMapper.selectList(any())).thenReturn(List.of(link("GSTUDENT", "U1")));
        when(groupPrivMapper.selectList(any())).thenReturn(List.of(priv("cart", "list")));

        Set<String> keys = service.privKeysOf("U1");

        assertEquals(Set.of("cart.list"), keys);
        verify(sysUserMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("账号没挂组：按 sys_user.role 兜底取到同组权限（本次修复的核心）")
    void fallsBackToRoleGroup() {
        when(groupUserMapper.selectList(any())).thenReturn(List.of());          // 没有任何组关系
        when(sysUserMapper.selectById("U2")).thenReturn(user("U2", "STUDENT")); // 角色是 STUDENT
        when(groupMapper.selectList(any())).thenReturn(List.of(group("GSTUDENT", "STUDENT")));
        when(groupPrivMapper.selectList(any()))
                .thenReturn(List.of(priv("cart", "list"), priv("user", "profile")));

        Set<String> keys = service.privKeysOf("U2");

        assertEquals(Set.of("cart.list", "user.profile"), keys);
        assertTrue(service.hasPriv("U2", "STUDENT", "user", "profile"));
    }

    @Test
    @DisplayName("账号没挂组且角色没有同名组：仍然默认拒绝")
    void noGroupNoRoleGroup() {
        when(groupUserMapper.selectList(any())).thenReturn(List.of());
        when(sysUserMapper.selectById("U3")).thenReturn(user("U3", "REVIEWER"));
        when(groupMapper.selectList(any())).thenReturn(List.of());

        assertTrue(service.privKeysOf("U3").isEmpty());
    }

    @Test
    @DisplayName("登录人 ADMIN：直接放行，不查权限")
    void adminBypass() {
        assertTrue(service.hasPriv("U4", "ADMIN", "admin", "anything"));
        verify(groupUserMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("自动入组：未入组时插入一行并清缓存")
    void ensureRoleGroupInserts() {
        when(groupMapper.selectList(any())).thenReturn(List.of(group("GSTUDENT", "STUDENT")));
        when(groupUserMapper.selectCount(any())).thenReturn(0L);
        when(groupUserMapper.insert(any(SysGroupUser.class))).thenReturn(1);

        service.ensureRoleGroup("U5", "STUDENT");

        verify(groupUserMapper).insert(Mockito.argThat(row ->
                "GSTUDENT".equals(row.getGroupId()) && "U5".equals(row.getUserId())));
    }

    @Test
    @DisplayName("自动入组：已在组里则不重复插入")
    void ensureRoleGroupIdempotent() {
        when(groupMapper.selectList(any())).thenReturn(List.of(group("GSTUDENT", "STUDENT")));
        when(groupUserMapper.selectCount(any())).thenReturn(1L);

        service.ensureRoleGroup("U6", "STUDENT");

        verify(groupUserMapper, never()).insert(any(SysGroupUser.class));
    }
}
