import { get } from '@/utils/request'

/** 订单配送轨迹 */
export interface TrackPoint {
  lat: number
  lng: number
}

export interface DeliveryTrack {
  orderId: string
  orderStatus: number
  /** PICKUP 骑手赶往商家 / DELIVERING 商家→顾客 */
  stage?: 'PICKUP' | 'DELIVERING'
  progress: number
  distanceKm: number
  remainingKm?: number
  etaMinutes: number
  /** 骑行路线折线：[lng, lat] 数组，由后端调高德规划 */
  polyline?: number[][]
  routeAvailable?: boolean
  centerLat: number
  centerLng: number
  shop: TrackPoint & { id: string; name: string; address?: string }
  customer: TrackPoint & { name?: string; address?: string }
  rider: TrackPoint & {
    id?: string
    name?: string
    online: boolean
  }
}

export function getTrack(orderId: string) {
  return get<DeliveryTrack>(`/delivery/${orderId}/track`)
}
