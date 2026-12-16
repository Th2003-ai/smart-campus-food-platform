import { get, post } from '@/utils/request'

/** 动态菜单项（后端 sys_menu） */
export interface MenuItem {
  id: string
  parentId: string
  menuName: string
  path: string
  icon?: string
  sort?: number
  perms?: string | null
}

export function getMyMenus() {
  return get<MenuItem[]>('/auth/menus')
}

/** 登录入参（对应后端 LoginRequest） */
export interface LoginParams {
  username: string
  password: string
}

/** 角色选项（用于「切换身份」） */
export interface RoleOption {
  code: string
  name: string
  portal?: string
}

/** 登录返回（对应后端 LoginResponse） */
export interface LoginResult {
  token: string
  userId: string
  role: string
  /** 所属端（sys_role.portal）：决定进入哪套页面 */
  portal?: string
  /** 登录后首页（sys_role.home_path） */
  homePath?: string
  nickname?: string
  avatar?: string
  /** 当前角色被授予的权限码，用于按权限显示/隐藏按钮 */
  perms?: string[]
  /** 该用户拥有的全部角色（可跨端） */
  roles?: string[]
  /** 角色选项：切换身份用 */
  roleOptions?: RoleOption[]
}

/**
 * 注册角色编码。
 *
 * <p>角色是数据（后端 sys_role 表），可注册角色由 {@code allow_register=1} 决定，
 * 所以这里不再写死联合类型，改为任意角色编码字符串。
 */
export type RegisterRole = string

/**
 * 注册入参（必须与后端 RegisterRequest 字段一一对应）
 *
 * 登录账号来源不同：
 *   学生 → studentNo（学号）
 *   商户 / 骑手 → phone（手机号）
 *
 * 三种角色的必填项不同，因此除公共字段外其余都是可选的，
 * 由页面按角色收集、后端按角色校验。
 */
export interface RegisterParams {
  role: RegisterRole
  password: string
  /** 手机号：商户/骑手同时作为登录账号 */
  phone: string

  // ---- 学生 ----
  /** 学号（学生必填，作为登录账号） */
  studentNo?: string
  /** 真实姓名（学生、骑手必填） */
  realName?: string
  college?: string
  grade?: string

  // ---- 商户 ----
  /** 商户名称（商户必填） */
  merchantName?: string
  contactName?: string
  /** 营业执照 / 经营许可编号 */
  licenseNo?: string

  // ---- 骑手 ----
  studentCardNo?: string
  /** 步行 / 自行车 / 电动车 */
  vehicleType?: string
}

/** 登录 */
export function login(data: LoginParams) {
  return post<LoginResult>('/auth/login', data)
}

/** 切换身份（账号有多个角色时），返回对应端的新 token */
export function switchRole(role: string) {
  return post<LoginResult>('/auth/switch-role', { role })
}

/** 注册 */
export function register(data: RegisterParams) {
  return post<void>('/auth/register', data)
}

/** 退出登录 */
export function logout() {
  return post<void>('/auth/logout')
}
