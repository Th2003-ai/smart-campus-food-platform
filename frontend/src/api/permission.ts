nopmimport { del, get, post, put } from '@/utils/request'

/** 一条授权项 */
export interface RolePermItem {
  permission: string
  dataScope: string
}

/** 权限矩阵：四个主体 × 权限码 */
export interface PermMatrix {
  roles: string[]
  /** 角色元信息（来自 sys_role 表，含中文名与是否内置） */
  roleMeta?: Array<{ code: string; name: string; builtin: boolean; status: number }>
  scopes: string[]
  perms: string[]
  granted: Record<string, Record<string, string>>
}

/** 成员行（不含密码） */
export interface SysUserRow {
  id: string
  username: string
  nickname?: string
  /** 主角色（决定登录端） */
  role: string
  /** 全部角色（多对多）；第一个为主角色 */
  roles?: string[]
  phone?: string
  status?: number
  lastLoginTime?: string
}

/** 新增成员入参 */
export interface CreateUserParams {
  username: string
  nickname?: string
  phone?: string
  role: string
  /** 不填则使用默认密码 Campus@2026 */
  password?: string
}

/** 新增成员的返回 */
export interface CreateUserResult {
  userId: string
  username: string
  role: string
  /** 用了默认密码时后端会回显，方便现场告知对方 */
  defaultPassword?: string | null
}

export function permMatrix() {
  return get<PermMatrix>('/admin/perm/matrix')
}

/** 整体覆盖某个角色的授权 */
export function saveRolePerms(role: string, items: RolePermItem[]) {
  return put<void>(`/admin/perm/roles/${role}`, items)
}

export function permUsers() {
  return get<SysUserRow[]>('/admin/perm/users')
}

/** 新增成员 */
export function createPermUser(data: CreateUserParams) {
  return post<CreateUserResult>('/admin/perm/users', data)
}

export function updateUserRole(id: string, role: string) {
  return put<void>(`/admin/perm/users/${id}/role`, { role })
}

/** 给成员分配多个角色（第一个为主角色） */
export function updateUserRoles(id: string, roles: string[]) {
  return put<void>(`/admin/perm/users/${id}/roles`, { roles })
}

/** 启用 / 停用（0 停用 1 启用） */
export function updateUserStatus(id: string, status: number) {
  return put<void>(`/admin/perm/users/${id}/status`, { status })
}

/** 重置密码 */
export function resetUserPassword(id: string, password: string) {
  return put<void>(`/admin/perm/users/${id}/password`, { password })
}

/** 个人权限项状态：跟随角色 / 个人额外授权 / 个人禁用 / 无权限 */
export type UserPermState = 'ROLE' | 'ALLOW' | 'DENY' | 'NONE'

export interface UserPermRow {
  code: string
  state: UserPermState
  /** 该权限码是否来自角色授权（用于 UI 显示“有/无”） */
  roleHas?: boolean
}

export interface UserPermMatrix {
  user: {
    id: string
    username: string
    nickname?: string
    role: string
    roleName: string
  }
  perms: UserPermRow[]
}

/** 某个成员的个人权限矩阵（角色权限 + 个人覆盖后的状态） */
export function userPermMatrix(id: string) {
  return get<UserPermMatrix>(`/admin/perm/users/${id}/permissions`)
}

/** 保存个人权限：整体覆盖；effect=ALLOW 额外授权 / DENY 单独禁用 */
export function saveUserPerms(id: string, items: Array<{ permission: string; effect: string }>) {
  return put<void>(`/admin/perm/users/${id}/permissions`, items)
}

/**
 * 删除成员（逻辑删除）。
 *
 * <p>删除后该账号无法登录，其角色下的用户数减少，角色才能被删除。
 * 后端会拒绝：删除自己、删除最后一个启用的管理员。
 */
export function deletePermUser(id: string) {
  return del<void>(`/admin/perm/users/${id}`)
}
