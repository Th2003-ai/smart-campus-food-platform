import { get, post } from '@/utils/request'
import type { PageResult } from '@/utils/request'

export interface AfterSale {
  id: string
  afterSaleNo: string
  orderId: string
  orderNo?: string
  userId?: string
  merchantId?: string
  type?: string
  reason: string
  description?: string
  evidence?: string
  applyAmount?: number
  approvedAmount?: number
  status: number
  merchantReply?: string
  platformReply?: string
  createTime?: string
  updateTime?: string
  finishTime?: string
}

export interface ApplyAfterSaleParams {
  orderId: string
  reason: string
  description?: string
  evidence?: string[]
}

export const AFTER_SALE_STATUS: Record<number, string> = {
  0: '待商家处理',
  1: '待平台仲裁',
  2: '已退款',
  3: '已驳回',
  4: '已撤销'
}

export function applyAfterSale(data: ApplyAfterSaleParams) {
  return post<AfterSale>('/after-sales', data)
}

export function listMyAfterSales() {
  return get<AfterSale[]>('/after-sales')
}

export function cancelAfterSale(id: string) {
  return post<AfterSale>(`/after-sales/${id}/cancel`)
}

export function listMerchantAfterSales(params?: { status?: number; pageNum?: number; pageSize?: number }) {
  return get<PageResult<AfterSale>>('/merchant/after-sales', params)
}

export function approveMerchantAfterSale(id: string, reply?: string) {
  return post<AfterSale>(`/merchant/after-sales/${id}/approve`, { reply })
}

export function rejectMerchantAfterSale(id: string, reply?: string) {
  return post<AfterSale>(`/merchant/after-sales/${id}/reject`, { reply })
}

export function listAdminAfterSales(params?: { status?: number; pageNum?: number; pageSize?: number }) {
  return get<PageResult<AfterSale>>('/admin/after-sales', params)
}

export function arbitrateAfterSale(id: string, approved: boolean, reply?: string) {
  return post<AfterSale>(`/admin/after-sales/${id}/arbitrate`, { approved, reply })
}
