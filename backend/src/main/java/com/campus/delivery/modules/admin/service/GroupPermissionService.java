package com.campus.delivery.modules.admin.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.delivery.common.api.ResultCode;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.admin.entity.SysGroup;
import com.campus.delivery.modules.admin.entity.SysGroupPriv;
import com.campus.delivery.modules.admin.entity.SysGroupUser;
import com.campus.delivery.modules.admin.mapper.SysGroupMapper;
import com.campus.delivery.modules.admin.mapper.SysGroupPrivMapper;
import com.campus.delivery.modules.admin.mapper.SysGroupUserMapper;
import com.campus.delivery.modules.user.entity.SysUser;
import com.campus.delivery.modules.user.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * ZenTao-style privilege model.
 *
 * <ul>
 *   <li>user -> groups (many to many), privileges = union of the groups;</li>
 *   <li>privilege item = module.method (controller + handler method);</li>
 *   <li>default deny: no row means forbidden;</li>
 *   <li>ADMIN bypasses everything (equivalent of zt_user.admin in ZenTao);</li>
 *   <li>{@code data_scope} is stored per item (ALL/SHOP/SELF) and only used by the
 *       admin UI for now - business services keep their own row level filters.</li>
 * </ul>
 */
// =====================================================================
// 【权限第二站】禅道式权限模型的“大脑”：负责算出“一个用户有哪些权限”，并管理 Redis 缓存。
// 禅道五条核心：① 用户不直接绑权限，权限配在“用户组”上；② 权限项 = 模块.方法；
// ③ 一人可属多组，权限取并集；④ 默认拒绝（没配就 403）；⑤ ADMIN 绕过一切。
// =====================================================================
@Slf4j
@Service
@RequiredArgsConstructor
public class GroupPermissionService {

    private static final String CACHE_KEY = "auth:gpriv:";        // Redis 缓存 key 前缀，完整 key = auth:gpriv:{userId}
    private static final Duration CACHE_TTL = Duration.ofMinutes(30); // 缓存有效期 30 分钟
    private static final String ADMIN_ROLE = "ADMIN";

    /**
     * 启动时是否清空权限缓存。
     *
     * <p>存在的必要性：直接改数据库（改组、改权限行、给账号补组）不会通知应用，
     * 而权限结果在 Redis 里缓存 30 分钟，会出现「库改了、也重启了，但用户还是 403」。
     * 启动时清一次，让「改库 → 重启」立刻生效。生产可置 false 避免重启抖动。
     */
    @Value("${campus.permission.clear-cache-on-startup:true}")
    private boolean clearCacheOnStartup;

    // 下面 4 个 Mapper 分别操作三张权限表 + 用户表；redisTemplate 负责读写缓存
    private final SysGroupMapper groupMapper;                     // sys_group 用户组表
    private final SysGroupUserMapper groupUserMapper;             // sys_group_user 组↔用户关系表
    private final SysGroupPrivMapper groupPrivMapper;             // sys_group_priv 组↔权限表
    private final SysUserMapper sysUserMapper;                    // sys_user 用户表
    private final StringRedisTemplate redisTemplate;

    // ------------------------------------------------------------ effective privileges

    public boolean isAdmin(String role) {
        return role != null && ADMIN_ROLE.equalsIgnoreCase(role);
    }

    public List<String> groupIdsOf(String userId) {
        if (!StringUtils.hasText(userId)) {
            return List.of();
        }
        List<SysGroupUser> rows = groupUserMapper.selectList(Wrappers.<SysGroupUser>lambdaQuery()
                .eq(SysGroupUser::getUserId, userId));
        List<String> ids = new ArrayList<>();
        rows.forEach(r -> ids.add(r.getGroupId()));
        return ids;
    }

    /**
     * Role codes of one user: the {@code code} of every group he belongs to.
     *
     * <p>{@code sys_group.code} is identical to {@code sys_role.code}
     * (STUDENT/MERCHANT/RIDER/ADMIN), so a group is also a role. Falls back to
     * {@code sys_user.role} when the user has no group link yet, letting legacy
     * accounts still log in.
     */
    public List<String> roleCodesOf(String userId) {
        if (!StringUtils.hasText(userId)) {
            return List.of();
        }
        LinkedHashSet<String> codes = new LinkedHashSet<>(); // LinkedHashSet 自动去重并保持顺序
        List<String> groupIds = groupIdsOf(userId);          // 先查这个用户属于哪些组
        if (!groupIds.isEmpty()) {
            // 组的 code 就是角色码（STUDENT/MERCHANT/RIDER/ADMIN），在哪个组就具备哪个角色
            groupMapper.selectList(Wrappers.<SysGroup>lambdaQuery()
                            .in(SysGroup::getId, groupIds))
                    .forEach(g -> {
                        if (StringUtils.hasText(g.getCode())) {
                            codes.add(g.getCode());
                        }
                    });
        }
        if (codes.isEmpty()) {
            // 兜底：老账号没配组时，退回 sys_user.role，保证历史账号也能正常登录
            SysUser user = sysUserMapper.selectById(userId);
            if (user != null && StringUtils.hasText(user.getRole())) {
                codes.add(user.getRole());
            }
        }
        return new ArrayList<>(codes);
    }

    /** module.method set of one user (union of all his groups), cached in redis */
    public Set<String> privKeysOf(String userId) {
        if (!StringUtils.hasText(userId)) {
            return Set.of();
        }
        String key = CACHE_KEY + userId;
        // 第一步：先查 Redis 缓存，命中就直接返回，不碰数据库（性能好）
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if (cached != null) {
                if (cached.isEmpty()) {
                    return Set.of();
                }
                return new LinkedHashSet<>(List.of(cached.split(","))); // 缓存里用逗号拼接，拆开还原成集合
            }
        } catch (Exception e) {
            // Redis 异常不影响主流程：降级为直接查数据库
            log.warn("read group privilege cache failed: userId={}, err={}", userId, e.getMessage());
        }
        // 第二步：缓存没命中，查用户所在组，再查这些组的全部权限
        List<String> groupIds = groupIdsOf(userId);
        // 兜底：账号没挂任何组时（历史数据 / 注册漏配），按 sys_user.role 找同名内置组。
        // 没有这个兜底，这类账号会「登录成功但每个接口都 403」——因为权限是默认拒绝的。
        if (groupIds.isEmpty()) {
            groupIds = roleGroupIdsOf(userId);
        }
        Set<String> keys = new LinkedHashSet<>();
        if (!groupIds.isEmpty()) {
            // 多组权限一次性查出，每条拼成 模块.方法；Set 自动去重 = 多组取并集
            groupPrivMapper.selectList(Wrappers.<SysGroupPriv>lambdaQuery()
                            .in(SysGroupPriv::getGroupId, groupIds))
                    .forEach(p -> keys.add(p.getModule() + "." + p.getMethod()));
        }
        // 第三步：把结果写回缓存，30 分钟内的请求直接复用
        try {
            redisTemplate.opsForValue().set(key, String.join(",", keys), CACHE_TTL);
        } catch (Exception e) {
            log.warn("write group privilege cache failed: userId={}, err={}", userId, e.getMessage());
        }
        return keys;
    }

    // 回答“某用户有没有某接口权限”：管理员直接 true；其他人看权限集合里是否包含这个 模块.方法
    public boolean hasPriv(String userId, String role, String module, String method) {
        if (isAdmin(role)) {
            return true; // ADMIN 绕过
        }
        return privKeysOf(userId).contains(module + "." + method);
    }

    /**
     * 兜底：按 {@code sys_user.role} 找到同名的内置组（{@code sys_group.code} 与角色码一致）。
     *
     * <p>用于账号漏配 {@code sys_group_user} 的场景（历史数据、注册流程漏写），
     * 让这类账号仍能拿到角色组权限，而不是登录成功后处处 403。
     */
    private List<String> roleGroupIdsOf(String userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || !StringUtils.hasText(user.getRole())) {
            return List.of();
        }
        List<SysGroup> groups = groupMapper.selectList(Wrappers.<SysGroup>lambdaQuery()
                .eq(SysGroup::getCode, user.getRole()));
        if (groups.isEmpty()) {
            log.debug("用户未分组，且角色没有同名用户组: userId={}, role={}", userId, user.getRole());
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        groups.forEach(g -> ids.add(g.getId()));
        return ids;
    }

    /**
     * 把用户挂到与其角色同名的内置组上。幂等：已在该组则直接返回。
     *
     * <p>注册、开通角色时调用，保证新账号天然带角色权限，不依赖人工在管理端补配。
     */
    public void ensureRoleGroup(String userId, String roleCode) {
        if (!StringUtils.hasText(userId) || !StringUtils.hasText(roleCode)) {
            return;
        }
        List<SysGroup> groups = groupMapper.selectList(Wrappers.<SysGroup>lambdaQuery()
                .eq(SysGroup::getCode, roleCode));
        if (groups.isEmpty()) {
            log.warn("角色没有同名用户组，跳过自动入组: role={}, userId={}", roleCode, userId);
            return;
        }
        SysGroup group = groups.get(0);
        Long exists = groupUserMapper.selectCount(Wrappers.<SysGroupUser>lambdaQuery()
                .eq(SysGroupUser::getGroupId, group.getId())
                .eq(SysGroupUser::getUserId, userId));
        if (exists != null && exists > 0) {
            return;
        }
        SysGroupUser row = new SysGroupUser();
        row.setGroupId(group.getId());
        row.setUserId(userId);
        groupUserMapper.insert(row);
        evictUser(userId);
        log.info("已把用户挂到角色组: userId={}, role={}, group={}", userId, roleCode, group.getId());
    }

    // 主动清掉某个用户的缓存——这是“改权限立刻生效”的关键：缓存一删，下次请求就重新查库
    public void evictUser(String userId) {
        if (StringUtils.hasText(userId)) {
            try {
                redisTemplate.delete(CACHE_KEY + userId);
            } catch (Exception e) {
                log.warn("evict group privilege cache failed: userId={}, err={}", userId, e.getMessage());
            }
        }
    }

    /**
     * 启动后清空全量权限缓存。
     *
     * <p>解决「直接改库 + 重启后仍被 30 分钟旧缓存挡住」的问题：重启即生效。
     * 缓存只是性能优化，清掉后下一个请求会重新查库，代价可以忽略。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void clearAllPrivCacheOnStartup() {
        if (!clearCacheOnStartup) {
            return;
        }
        try {
            Set<String> keys = redisTemplate.keys(CACHE_KEY + "*");
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.delete(keys);
                log.info("启动时已清理用户组权限缓存 {} 条（campus.permission.clear-cache-on-startup=true）", keys.size());
            }
        } catch (Exception e) {
            // Redis 不可用不影响启动：权限会退化为直接查库
            log.warn("启动清理权限缓存失败（不影响运行）: {}", e.getMessage());
        }
    }

    // 清掉整个组的缓存：先查出组内所有成员，逐个清（组权限一变，全组人都要重新加载）
    private void evictGroup(String groupId) {
        List<SysGroupUser> rows = groupUserMapper.selectList(Wrappers.<SysGroupUser>lambdaQuery()
                .eq(SysGroupUser::getGroupId, groupId));
        rows.forEach(r -> evictUser(r.getUserId()));
    }

    // ------------------------------------------------------------ admin side

    public List<SysGroup> groups() {
        return groupMapper.selectList(Wrappers.<SysGroup>lambdaQuery()
                .orderByDesc(SysGroup::getBuiltin)
                .orderByAsc(SysGroup::getCode));
    }

    public Map<String, Object> matrix() {
        List<SysGroup> groups = groups();
        List<SysGroupPriv> privs = groupPrivMapper.selectList(Wrappers.<SysGroupPriv>lambdaQuery());
        Map<String, List<String>> granted = new LinkedHashMap<>();
        Map<String, Map<String, String>> scopes = new LinkedHashMap<>();
        for (SysGroup g : groups) {
            granted.put(g.getId(), new ArrayList<>());
            scopes.put(g.getId(), new LinkedHashMap<>());
        }
        for (SysGroupPriv p : privs) {
            if (!granted.containsKey(p.getGroupId())) {
                continue;
            }
            granted.get(p.getGroupId()).add(p.getModule() + "." + p.getMethod());
            scopes.get(p.getGroupId()).put(p.getModule() + "." + p.getMethod(),
                    p.getDataScope() == null ? "ALL" : p.getDataScope());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> groupViews = new ArrayList<>();
        for (SysGroup g : groups) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", g.getId());
            v.put("code", g.getCode());
            v.put("name", g.getName());
            v.put("builtin", g.getBuiltin());
            v.put("remark", g.getRemark());
            groupViews.add(v);
        }
        out.put("groups", groupViews);
        out.put("granted", granted);
        out.put("scopes", scopes);
        out.put("scopesAllowed", List.of("ALL", "SHOP", "SELF"));
        return out;
    }

    /** replace the whole privilege set of one group (same semantics as ZenTao save) */
    @Transactional // 全量覆盖保存（禅道语义）：删和插放在同一个事务里，要么全成功要么全回滚
    public void saveGroupPriv(String groupId, List<Map<String, String>> items) {
        SysGroup group = groupMapper.selectById(groupId);
        if (group == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        // 1) 先删掉这个组的所有旧权限，不管你实际改了几个
        groupPrivMapper.delete(Wrappers.<SysGroupPriv>lambdaQuery().eq(SysGroupPriv::getGroupId, groupId));
        if (items != null) {
            // 2) 再把页面勾选的权限一条条插回去
            for (Map<String, String> item : items) {
                String module = item.get("module");
                String method = item.get("method");
                if (!StringUtils.hasText(module) || !StringUtils.hasText(method)) {
                    continue;
                }
                SysGroupPriv p = new SysGroupPriv();
                p.setGroupId(groupId);
                p.setModule(module.trim());
                p.setMethod(method.trim());
                String scope = item.get("dataScope");
                p.setDataScope(StringUtils.hasText(scope) ? scope.trim().toUpperCase() : "ALL");
                groupPrivMapper.insert(p);
            }
        }
        // 3) 清缓存，组内成员下一个请求立刻拿到新权限（不用重启、不用等30分钟）
        evictGroup(groupId);
        log.info("group privilege saved: group={}, items={}", groupId, items == null ? 0 : items.size());
    }

    public SysGroup createGroup(String name, String code, String remark) {
        if (!StringUtils.hasText(name)) {
            throw new BusinessException(ResultCode.PARAM_ERROR);
        }
        String finalCode = StringUtils.hasText(code) ? code.trim().toUpperCase() : "G" + System.currentTimeMillis();
        Long exists = groupMapper.selectCount(Wrappers.<SysGroup>lambdaQuery().eq(SysGroup::getCode, finalCode));
        if (exists != null && exists > 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "组编码已存在");
        }
        SysGroup g = new SysGroup();
        g.setId("G" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase());
        g.setCode(finalCode);
        g.setName(name.trim());
        g.setBuiltin(0);
        g.setRemark(remark);
        groupMapper.insert(g);
        return g;
    }

    @Transactional
    public void deleteGroup(String groupId) {
        SysGroup g = groupMapper.selectById(groupId);
        if (g == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        if (g.getBuiltin() != null && g.getBuiltin() == 1) {
            throw new BusinessException(ResultCode.PARAM_ERROR.getCode(), "内置用户组不允许删除");
        }
        groupPrivMapper.delete(Wrappers.<SysGroupPriv>lambdaQuery().eq(SysGroupPriv::getGroupId, groupId));
        groupUserMapper.delete(Wrappers.<SysGroupUser>lambdaQuery().eq(SysGroupUser::getGroupId, groupId));
        groupMapper.deleteById(groupId);
    }

    /** users with their groups, for the member tab */
    public List<Map<String, Object>> users() {
        List<SysUser> users = sysUserMapper.selectList(Wrappers.<SysUser>lambdaQuery()
                .orderByAsc(SysUser::getRole));
        List<SysGroupUser> links = groupUserMapper.selectList(Wrappers.<SysGroupUser>lambdaQuery());
        Map<String, List<String>> byUser = new LinkedHashMap<>();
        for (SysGroupUser link : links) {
            byUser.computeIfAbsent(link.getUserId(), k -> new ArrayList<>()).add(link.getGroupId());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (SysUser u : users) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", u.getId());
            v.put("username", u.getUsername());
            v.put("nickname", u.getNickname());
            v.put("role", u.getRole());
            v.put("status", u.getStatus());
            v.put("groupIds", byUser.getOrDefault(u.getId(), List.of()));
            out.add(v);
        }
        out.sort(Comparator.comparing(m -> String.valueOf(m.get("role"))));
        return out;
    }

    @Transactional // 给一个用户分配组（全量覆盖），同样在事务里完成
    public void setUserGroups(String userId, List<String> groupIds) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ResultCode.NOT_FOUND);
        }
        // 1) 先删掉这个用户的旧组关系
        groupUserMapper.delete(Wrappers.<SysGroupUser>lambdaQuery().eq(SysGroupUser::getUserId, userId));
        if (groupIds != null) {
            // 2) 再按新选择插关系（一个人可属多个组）
            for (String groupId : groupIds) {
                if (!StringUtils.hasText(groupId) || groupMapper.selectById(groupId) == null) {
                    continue;
                }
                SysGroupUser link = new SysGroupUser();
                link.setGroupId(groupId);
                link.setUserId(userId);
                groupUserMapper.insert(link);
            }
        }
        // 3) 清该用户缓存，新身份下一个请求立即生效
        evictUser(userId);
    }
}
