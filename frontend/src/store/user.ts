import { defineStore } from 'pinia'

import {
  login as loginApi,
  logout as logoutApi,
  switchRole as switchRoleApi,
  type LoginParams,
  type LoginResult,
  type RoleOption
} from '@/api/auth'
import { PERMS_KEY, ROLE_KEY, TOKEN_KEY } from '@/utils/request'

/**
 * 内置四端角色码。
 *
 * <p>角色已经数据化（后端 sys_role 表），这里只保留内置四端的常量用于路由映射；
 * 动态新增的角色没有专属工作台时，登录后落到 /no-workspace。
 */
export const ROLE = {
  STUDENT: 'STUDENT',
  MERCHANT: 'MERCHANT',
  RIDER: 'RIDER',
  ADMIN: 'ADMIN'
} as const

/** 内置角色的默认首页；未命中的角色走 /no-workspace */
export const ROLE_HOME: Record<string, string> = {
  [ROLE.STUDENT]: '/student/home',
  [ROLE.MERCHANT]: '/merchant/dashboard',
  [ROLE.RIDER]: '/rider/hall',
  [ROLE.ADMIN]: '/admin/dashboard'
}

/** 管理员通配码，拥有它等于拥有一切权限（与后端 PermissionService.WILDCARD 一致） */
export const PERM_WILDCARD = 'admin:all'

function readPerms(): string[] {
  try {
    const raw = sessionStorage.getItem(PERMS_KEY)
    const parsed = raw ? JSON.parse(raw) : []
    return Array.isArray(parsed) ? (parsed as string[]) : []
  } catch {
    return []
  }
}

function readJson<T>(key: string, fallback: T): T {
  try {
    const raw = sessionStorage.getItem(key)
    return raw ? (JSON.parse(raw) as T) : fallback
  } catch {
    return fallback
  }
}

export const useUserStore = defineStore('user', {
  state: () => ({
    token: sessionStorage.getItem(TOKEN_KEY) || '',
    role: sessionStorage.getItem(ROLE_KEY) || '',
    /** 所属端（sys_role.portal），决定能进哪套页面 */
    portal: sessionStorage.getItem('CAMPUS_PORTAL') || '',
    /** 登录首页（sys_role.home_path） */
    homePath: sessionStorage.getItem('CAMPUS_HOME') || '',
    userId: '',
    nickname: '',
    /** 当前角色被授予的权限码（登录时由后端下发） */
    perms: readPerms(),
    /** 该用户拥有的全部角色（可跨端） */
    roles: readJson<string[]>('CAMPUS_ROLES', []),
    /** 角色选项：切换身份下拉用 */
    roleOptions: readJson<RoleOption[]>('CAMPUS_ROLE_OPTIONS', [])
  }),

  getters: {
    isLogin: (state) => !!state.token,
    /** 当前可访问的端：优先 portal，老 token 没有 portal 时退回角色码 */
    currentPortal: (state) => state.portal || state.role,
    home: (state) =>
      state.homePath || ROLE_HOME[state.portal || state.role] || '/no-workspace',
    /** 是否拥有某个权限码（admin:all 通配） */
    hasPerm: (state) => (code?: string) => {
      if (!code) return true
      // 后端未下发 perms（老版本后端）时不做前端限制，交给后端 403 兜底
      if (state.perms.length === 0) return true
      if (state.perms.includes(PERM_WILDCARD)) return true
      return state.perms.includes(code)
    },
    /** 任意一个权限码即可 */
    hasAnyPerm: (state) => (codes: string[] = []) => {
      if (!codes.length) return true
      if (state.perms.length === 0) return true
      if (state.perms.includes(PERM_WILDCARD)) return true
      return codes.some((code) => state.perms.includes(code))
    }
  },

  actions: {
    /** 登录成功后统一写入本地登录态 */
    applyLoginResult(result: LoginResult) {
      this.token = result.token
      this.role = result.role
      this.portal = result.portal || ''
      this.homePath = result.homePath || ''
      this.userId = result.userId
      this.nickname = result.nickname || ''
      this.perms = result.perms || []
      this.roles = result.roles || []
      this.roleOptions = result.roleOptions || []
      sessionStorage.setItem(TOKEN_KEY, result.token)
      sessionStorage.setItem(ROLE_KEY, result.role)
      sessionStorage.setItem('CAMPUS_PORTAL', this.portal)
      sessionStorage.setItem('CAMPUS_HOME', this.homePath)
      sessionStorage.setItem(PERMS_KEY, JSON.stringify(this.perms))
      sessionStorage.setItem('CAMPUS_USER_ID', this.userId)
      sessionStorage.setItem('CAMPUS_ROLES', JSON.stringify(this.roles))
      sessionStorage.setItem('CAMPUS_ROLE_OPTIONS', JSON.stringify(this.roleOptions))
    },

    async login(params: LoginParams) {
      const result = await loginApi(params)
      this.applyLoginResult(result)
      return result
    },

    /** 切换身份：用另一个角色重新换 token（可跨端） */
    async switchRole(role: string) {
      const result = await switchRoleApi(role)
      this.applyLoginResult(result)
      return result
    },

    async logout() {
      try {
        await logoutApi()
      } finally {
        this.reset()
      }
    },

    reset() {
      this.token = ''
      this.role = ''
      this.portal = ''
      this.homePath = ''
      this.userId = ''
      this.nickname = ''
      this.perms = []
      this.roles = []
      this.roleOptions = []
      sessionStorage.removeItem(TOKEN_KEY)
      sessionStorage.removeItem(ROLE_KEY)
      sessionStorage.removeItem('CAMPUS_PORTAL')
      sessionStorage.removeItem('CAMPUS_HOME')
      sessionStorage.removeItem(PERMS_KEY)
      sessionStorage.removeItem('CAMPUS_USER_ID')
      sessionStorage.removeItem('CAMPUS_ROLES')
      sessionStorage.removeItem('CAMPUS_ROLE_OPTIONS')
    }
  }
})
