import { get, post, put } from '@/utils/request'

/** 任务最近一次执行结果 */
export interface TaskLastRun {
  taskName: string
  triggerType: string
  status: string
  scanned: number | null
  affected: number | null
  durationMs: number | null
  message: string | null
  error: string | null
  createTime: string
}

/** 任务清单项 */
export interface TaskItem {
  name: string
  title: string
  schedule: string
  description: string
  enabled: boolean
  lastRun: TaskLastRun | null
}

/** 手动触发返回 */
export interface TaskRunResult {
  scanned: number
  affected: number
  message: string | null
}

/** 执行记录 */
export interface TaskLog {
  id: string
  taskName: string
  taskTitle: string
  triggerType: string
  status: string
  scanned: number
  affected: number
  durationMs: number
  message: string | null
  error: string | null
  node: string
  createTime: string
}

export function listTasks() {
  return get<TaskItem[]>('/admin/tasks')
}

export function listTaskLogs(taskName?: string, limit = 50) {
  return get<TaskLog[]>('/admin/tasks/logs', { taskName, limit })
}

export function runTask(name: string) {
  return post<TaskRunResult>(`/admin/tasks/${name}/run`)
}

export function setTaskEnabled(name: string, enabled: boolean) {
  return put<void>(`/admin/tasks/${name}/enabled?enabled=${enabled}`)
}