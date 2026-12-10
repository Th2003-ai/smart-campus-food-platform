import { get } from '@/utils/request'

export interface CacheStats {
  up: boolean
  hits: number
  misses: number
  hitRate: number | null
  keys: number
  usedMemoryKb: number
  clients: number
  comSelect: number
}

export interface HotDish {
  dishId: string
  dishName: string
  score: number
}

export interface GrabRow {
  orderNo: string
  riderId: string
  result: number
  failReason: string | null
  time: string
}

export interface MonitorOverview {
  cache: CacheStats
  hot: HotDish[]
  grab: GrabRow[]
}

export const monitorOverview = (topN = 8) =>
  get<MonitorOverview>('/admin/monitor/overview', { topN })