import { get, post } from '@/utils/request'

export type BehaviorAction = 'VIEW' | 'ADD_CART' | 'ORDER' | 'FAVORITE'

export interface BehaviorPayload {
  dishId: string
  shopId?: string
  action?: BehaviorAction
}

/** 上报一条用户行为（浏览/加购/下单/收藏），失败不打扰用户 */
export function recordBehavior(payload: BehaviorPayload) {
  return post<void>('/behavior', { action: 'VIEW', ...payload })
}

/** 近 N 小时热门菜品（数据库聚合） */
export function hotBehaviors(hours = 24, limit = 10, action: BehaviorAction = 'VIEW') {
  return get<Array<Record<string, unknown>>>('/behavior/hot', { hours, limit, action })
}

/** Flink 实时热度榜（Redis ZSet，30 秒窗口） */
export function flinkHotBehaviors(limit = 10) {
  return get<Array<Record<string, unknown>>>('/behavior/flink-hot', { limit })
}
