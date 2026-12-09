import { del, get } from '@/utils/request'
import type { PageResult } from '@/utils/request'

/** 与后端 OperationLogView 对应 */
export interface OperationLogItem {
  id: string
  userId?: string
  username?: string
  role?: string
  module?: string
  action?: string
  targetId?: string
  uri?: string
  ip?: string
  costMs?: number
  createTime?: string
  success?: boolean
  errorMessage?: string
  detail?: string
}

export interface OperationLogQuery {
  pageNum: number
  pageSize: number
  userId?: string
  module?: string
  keyword?: string
  startTime?: string
  endTime?: string
}

/** 分页查询操作日志（管理端） */
export function pageLogs(params: OperationLogQuery) {
  return get<PageResult<OperationLogItem>>('/admin/logs', { ...params })
}

/** 日志中出现过的模块，用于筛选下拉框 */
export function logModules() {
  return get<string[]>('/admin/logs/modules')
}

/** 单条日志详情 */
export function logDetail(id: string) {
  return get<OperationLogItem>(`/admin/logs/${id}`)
}

/** 清理 beforeDays 天之前的日志（后端最少保留 7 天） */
export function cleanLogs(beforeDays = 30) {
  return del<number>('/admin/logs', { beforeDays })
}
