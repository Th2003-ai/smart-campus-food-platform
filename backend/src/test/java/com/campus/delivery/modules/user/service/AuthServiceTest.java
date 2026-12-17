package com.campus.delivery.modules.user.service;

import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.common.util.PasswordGenerator;
import com.campus.delivery.modules.admin.entity.SysRole;
import com.campus.delivery.modules.admin.service.GroupPermissionService;
import com.campus.delivery.modules.admin.service.PermissionService;
import com.campus.delivery.modules.admin.service.RoleService;
import com.campus.delivery.modules.delivery.service.DeliveryService;
import com.campus.delivery.modules.shop.service.ShopService;
import com.campus.delivery.modules.user.dto.LoginRequest;
import com.campus.delivery.modules.user.dto.LoginResponse;
import com.campus.delivery.modules.user.dto.RegisterRequest;
import com.campus.delivery.modules.user.entity.DietProfile;
import com.campus.delivery.modules.user.entity.Student;
import com.campus.delivery.modules.user.entity.SysUser;
import com.campus.delivery.modules.user.mapper.DietProfileMapper;
import com.campus.delivery.modules.user.mapper.StudentMapper;
import com.campus.delivery.modules.user.mapper.SysUserMapper;
import com.campus.delivery.security.JwtUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AuthService 单元测试：登录鉴权、角色校验、注册、退出黑名单。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuthServiceTest {

    @Mock private SysUserMapper sysUserMapper;
    @Mock private StudentMapper studentMapper;
    @Mock private DietProfileMapper dietProfileMapper;
    @Mock private JwtUtils jwtUtils;
    @Mock private RedisTemplate<String, Object> redisTemplate;
    @Mock private ShopService shopService;
    @Mock private DeliveryService deliveryService;
    @Mock private PermissionService permissionService;
    @Mock private RoleService roleService;
    @Mock private GroupPermissionService groupPermissionService;
    @Mock private ValueOperations<String, Object> valueOps;

    @InjectMocks private AuthService authService;

    private final String encoded = PasswordGenerator.encode("secret1");

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(sysUserMapper.insert(any(SysUser.class))).thenAnswer(inv -> {
            SysUser user = inv.getArgument(0);
            user.setId("u1");
            return 1;
        });
        when(jwtUtils.generateToken(any())).thenReturn("jwt-token");
        when(jwtUtils.getExpireMinutes()).thenReturn(720L);
        when(permissionService.effectivePerms(anyString(), anyString())).thenReturn(Set.of("dish:read"));
        // 角色来自用户组（禅道模式），默认给一个学生组，个别用例可覆盖
        when(groupPermissionService.roleCodesOf(anyString())).thenReturn(List.of("STUDENT"));
        when(groupPermissionService.privKeysOf(anyString())).thenReturn(Set.of("dish:read"));
    }

    // ------------------------------------------------------------------
    // 登录
    // ------------------------------------------------------------------

    @Test
    @DisplayName("登录成功：签发 Token、下发角色/端/首页/权限与角色选项")
    void login_success() {
        SysUser user = user("u1", "s001", "STUDENT", 1);
        user.setNickname("张三");
        user.setAvatar("a.png");
        when(sysUserMapper.selectOne(any())).thenReturn(user);
        when(groupPermissionService.roleCodesOf("u1")).thenReturn(List.of("STUDENT"));
        when(roleService.requireEnabled("STUDENT")).thenReturn(role("STUDENT", "学生", "STUDENT", "/student/home"));

        LoginResponse response = authService.login(login("s001", "secret1", "student"));

        assertThat(response.getToken()).isEqualTo("jwt-token");
        assertThat(response.getUserId()).isEqualTo("u1");
        assertThat(response.getUsername()).isEqualTo("s001");
        assertThat(response.getNickname()).isEqualTo("张三");
        assertThat(response.getRole()).isEqualTo("STUDENT");
        assertThat(response.getPortal()).isEqualTo("STUDENT");
        assertThat(response.getHomePath()).isEqualTo("/student/home");
        assertThat(response.getExpiresIn()).isEqualTo(720L * 60);
        assertThat(response.getPerms()).containsExactly("dish:read");
        assertThat(response.getRoles()).containsExactly("STUDENT");
        assertThat(response.getRoleOptions()).hasSize(1);
        assertThat(response.getRoleOptions().get(0)).containsEntry("code", "STUDENT");
        verify(sysUserMapper).updateById(any(SysUser.class));
    }

    @Test
    @DisplayName("账号不存在：统一提示，不暴露账号是否存在")
    void login_userNotFound() {
        when(sysUserMapper.selectOne(any())).thenReturn(null);

        BusinessException ex = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> authService.login(login("nobody", "secret1", null)), BusinessException.class);
        assertThat(ex.getCode()).isEqualTo(10001);
        assertThat(ex.getMessage()).isEqualTo("账号或密码错误");
    }

    @Test
    @DisplayName("账号被停用：在密码校验前拦截")
    void login_accountDisabled() {
        when(sysUserMapper.selectOne(any())).thenReturn(user("u1", "s001", "STUDENT", 0));

        assertThatThrownBy(() -> authService.login(login("s001", "secret1", null)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10002);
    }

    @Test
    @DisplayName("密码错误：返回统一提示")
    void login_wrongPassword() {
        when(sysUserMapper.selectOne(any())).thenReturn(user("u1", "s001", "STUDENT", 1));

        assertThatThrownBy(() -> authService.login(login("s001", "bad-pass", null)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10001);
    }

    @Test
    @DisplayName("登录入口与账号角色不匹配：拒绝")
    void login_roleMismatch() {
        when(sysUserMapper.selectOne(any())).thenReturn(user("u1", "s001", "STUDENT", 1));
        when(groupPermissionService.roleCodesOf("u1")).thenReturn(List.of("STUDENT"));

        assertThatThrownBy(() -> authService.login(login("s001", "secret1", "MERCHANT")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10003);
    }

    @Test
    @DisplayName("账号没有任何可用角色：拒绝登录")
    void login_noActiveRole() {
        when(sysUserMapper.selectOne(any())).thenReturn(user("u1", "s001", "STUDENT", 1));
        when(groupPermissionService.roleCodesOf("u1")).thenReturn(List.of("STUDENT"));
        when(roleService.requireEnabled("STUDENT")).thenThrow(new BusinessException(10031, "角色停用"));

        assertThatThrownBy(() -> authService.login(login("s001", "secret1", null)))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10031);
    }

    @Test
    @DisplayName("主角色停用时自动退到其它可用角色")
    void login_primaryRoleDisabled_fallsBack() {
        SysUser user = user("u1", "s001", "STUDENT", 1);
        when(sysUserMapper.selectOne(any())).thenReturn(user);
        when(groupPermissionService.roleCodesOf("u1")).thenReturn(List.of("STUDENT", "MERCHANT"));
        when(roleService.requireEnabled("STUDENT")).thenThrow(new BusinessException(10031, "角色停用"));
        when(roleService.requireEnabled("MERCHANT")).thenReturn(role("MERCHANT", "商户", "MERCHANT", "/merchant/home"));

        LoginResponse response = authService.login(login("s001", "secret1", null));

        assertThat(response.getRole()).isEqualTo("MERCHANT");
        assertThat(response.getRoles()).containsExactly("STUDENT", "MERCHANT");
        // 停用角色不进入「切换身份」下拉
        assertThat(response.getRoleOptions()).hasSize(1);
    }

    // ------------------------------------------------------------------
    // 切换身份
    // ------------------------------------------------------------------

    @Test
    @DisplayName("切换身份：角色为空/账号不存在/账号停用/无该角色均拒绝")
    void switchRole_failures() {
        assertThatThrownBy(() -> authService.switchRole("u1", " "))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(400);

        when(sysUserMapper.selectById("u1")).thenReturn(null);
        assertThatThrownBy(() -> authService.switchRole("u1", "MERCHANT"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(401);

        when(sysUserMapper.selectById("u1")).thenReturn(user("u1", "s001", "STUDENT", 0));
        assertThatThrownBy(() -> authService.switchRole("u1", "MERCHANT"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(401);

        when(sysUserMapper.selectById("u1")).thenReturn(user("u1", "s001", "STUDENT", 1));
        when(groupPermissionService.roleCodesOf("u1")).thenReturn(List.of("STUDENT"));
        assertThatThrownBy(() -> authService.switchRole("u1", "MERCHANT"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(403);
    }

    @Test
    @DisplayName("切换身份成功：签发目标角色 Token")
    void switchRole_success() {
        when(sysUserMapper.selectById("u1")).thenReturn(user("u1", "s001", "STUDENT", 1));
        when(groupPermissionService.roleCodesOf("u1")).thenReturn(List.of("STUDENT", "MERCHANT"));
        when(roleService.requireEnabled("MERCHANT")).thenReturn(role("MERCHANT", "商户", "MERCHANT", "/m"));
        when(roleService.requireEnabled("STUDENT")).thenReturn(role("STUDENT", "学生", "STUDENT", "/s"));

        LoginResponse response = authService.switchRole("u1", " merchant ");

        assertThat(response.getRole()).isEqualTo("MERCHANT");
        assertThat(response.getPortal()).isEqualTo("MERCHANT");
    }

    // ------------------------------------------------------------------
    // 注册
    // ------------------------------------------------------------------

    @Test
    @DisplayName("学生注册成功：账号 + 学生档案 + 空白饮食档案")
    void register_student_success() {
        when(roleService.requireRegisterable("STUDENT")).thenReturn(role("STUDENT", "学生", "STUDENT", "/s"));
        when(sysUserMapper.selectOne(any())).thenReturn(null);

        RegisterRequest request = register("STUDENT");
        request.setStudentNo(" 20260001 ");
        request.setRealName("李四");
        request.setCollege("计算机");
        request.setGrade("2026");
        authService.register(request);

        verify(sysUserMapper).insert(any(SysUser.class));
        verify(studentMapper).insert(any(Student.class));
        verify(dietProfileMapper).insert(any(DietProfile.class));
    }

    @Test
    @DisplayName("学号已注册：拒绝")
    void register_usernameExists() {
        when(roleService.requireRegisterable("STUDENT")).thenReturn(role("STUDENT", "学生", "STUDENT", "/s"));
        when(sysUserMapper.selectOne(any())).thenReturn(new SysUser());

        BusinessException ex = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> authService.register(register("STUDENT")), BusinessException.class);
        assertThat(ex.getCode()).isEqualTo(10004);
        assertThat(ex.getMessage()).isEqualTo("该学号已注册");
    }

    @Test
    @DisplayName("学生注册缺学号 / 学号超长：拒绝")
    void register_studentNoInvalid() {
        when(roleService.requireRegisterable("STUDENT")).thenReturn(role("STUDENT", "学生", "STUDENT", "/s"));
        when(sysUserMapper.selectOne(any())).thenReturn(null);

        RegisterRequest missing = register("STUDENT");
        missing.setStudentNo("  ");
        assertThatThrownBy(() -> authService.register(missing))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10008);

        RegisterRequest tooLong = register("STUDENT");
        tooLong.setStudentNo("123456789012345678901");
        assertThatThrownBy(() -> authService.register(tooLong))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10008);
    }

    @Test
    @DisplayName("商户注册缺商户名：拒绝")
    void register_merchant_missingName() {
        when(roleService.requireRegisterable("MERCHANT")).thenReturn(role("MERCHANT", "商户", "MERCHANT", "/m"));
        when(sysUserMapper.selectOne(any())).thenReturn(null);

        RegisterRequest request = register("MERCHANT");
        request.setMerchantName("  ");

        assertThatThrownBy(() -> authService.register(request))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10008);
    }

    @Test
    @DisplayName("商户注册成功：手机号作为账号，写商户档案")
    void register_merchant_success() {
        when(roleService.requireRegisterable("MERCHANT")).thenReturn(role("MERCHANT", "商户", "MERCHANT", "/m"));
        when(sysUserMapper.selectOne(any())).thenReturn(null);

        RegisterRequest request = register("MERCHANT");
        request.setMerchantName("一食堂麻辣香锅");
        request.setRealName("王老板");
        request.setContactName(" ");
        authService.register(request);

        verify(shopService).registerMerchantProfile(eq("u1"), eq("一食堂麻辣香锅"), eq("王老板"),
                eq("13800000000"), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    @DisplayName("骑手注册缺真实姓名：拒绝；填写完整则写入骑手档案")
    void register_rider() {
        when(roleService.requireRegisterable("RIDER")).thenReturn(role("RIDER", "骑手", "RIDER", "/r"));
        when(sysUserMapper.selectOne(any())).thenReturn(null);

        RegisterRequest missing = register("RIDER");
        missing.setRealName("");
        assertThatThrownBy(() -> authService.register(missing))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10008);

        RegisterRequest ok = register("RIDER");
        ok.setRealName("赵六");
        ok.setStudentCardNo("20260002");
        ok.setVehicleType("电动车");
        authService.register(ok);
        verify(deliveryService).registerRiderProfile("u1", "赵六", "20260002", "电动车");
    }

    @Test
    @DisplayName("未选择注册角色 / 角色不允许自助注册：拒绝")
    void register_roleInvalid() {
        RegisterRequest blank = register("STUDENT");
        blank.setRole(" ");
        assertThatThrownBy(() -> authService.register(blank))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10008);

        when(roleService.requireRegisterable("ADMIN")).thenThrow(new BusinessException(10007, "该角色不允许注册"));
        assertThatThrownBy(() -> authService.register(register("ADMIN")))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(10007);
    }

    // ------------------------------------------------------------------
    // 退出 / 黑名单
    // ------------------------------------------------------------------

    @Test
    @DisplayName("退出登录：Token 进黑名单，TTL = 剩余有效期")
    void logout_writesBlacklist() {
        when(jwtUtils.getRemainingSeconds("token-1")).thenReturn(100L);

        authService.logout("Bearer token-1");

        verify(valueOps).set(eq(RedisKeys.TOKEN_BLACKLIST + "token-1"), anyLong(),
                eq(100L), eq(TimeUnit.SECONDS));
    }

    @Test
    @DisplayName("退出登录：无 Token / 已过期不写黑名单")
    void logout_noop() {
        authService.logout(null);
        authService.logout("  ");
        verify(valueOps, never()).set(anyString(), any(), anyLong(), any(TimeUnit.class));

        when(jwtUtils.getRemainingSeconds("expired")).thenReturn(0L);
        authService.logout("Bearer expired");
        verify(valueOps, never()).set(anyString(), any(), anyLong(), any(TimeUnit.class));
    }

    @Test
    @DisplayName("黑名单查询：空 Token 返回 false；Redis 异常降级放行")
    void isTokenBlacklisted() {
        assertThat(authService.isTokenBlacklisted(null)).isFalse();
        assertThat(authService.isTokenBlacklisted(" ")).isFalse();

        when(redisTemplate.hasKey(RedisKeys.TOKEN_BLACKLIST + "t1")).thenReturn(true);
        assertThat(authService.isTokenBlacklisted("t1")).isTrue();

        when(redisTemplate.hasKey(RedisKeys.TOKEN_BLACKLIST + "t2")).thenThrow(new RuntimeException("down"));
        assertThat(authService.isTokenBlacklisted("t2")).isFalse();
    }

    // ------------------------------------------------------------------
    // 辅助构造
    // ------------------------------------------------------------------

    private LoginRequest login(String username, String password, String role) {
        LoginRequest request = new LoginRequest();
        request.setUsername(username);
        request.setPassword(password);
        request.setRole(role);
        return request;
    }

    private SysUser user(String id, String username, String role, int status) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setPassword(encoded);
        user.setRole(role);
        user.setStatus(status);
        return user;
    }

    private SysRole role(String code, String name, String portal, String homePath) {
        SysRole role = new SysRole();
        role.setCode(code);
        role.setName(name);
        role.setPortal(portal);
        role.setHomePath(homePath);
        role.setStatus(1);
        return role;
    }

    private RegisterRequest register(String role) {
        RegisterRequest request = new RegisterRequest();
        request.setRole(role);
        request.setPassword("pass123456");
        request.setPhone("13800000000");
        request.setStudentNo("20260001");
        request.setRealName("李四");
        request.setMerchantName("一食堂麻辣香锅");
        return request;
    }
}