import { defineStore } from 'pinia'

import { listCart, type CartItem } from '@/api/cart'

/** 购物车按店铺分组（多店铺可共存，分别结算） */
export interface CartGroup {
  shopId: string
  shopName: string
  items: CartItem[]
  selectedCount: number
  selectedAmount: number
}

/**
 * 购物车状态。
 *
 * <p>购物车数据以服务端为准；一个订单只包含一家店铺的菜，
 * 但购物车本身可以同时放多家店铺的菜，结算时按店铺分组下单。
 */
export const useCartStore = defineStore('cart', {
  state: () => ({
    items: [] as CartItem[],
    loading: false
  }),

  getters: {
    /** 已勾选条数（全部店铺） */
    selectedCount: (state) => state.items.filter((item) => item.selected === 1).length,
    /** 已勾选金额合计（全部店铺） */
    selectedAmount: (state) =>
      state.items
        .filter((item) => item.selected === 1)
        .reduce((sum, item) => sum + (item.price || 0) * item.quantity, 0),
    /** 按店铺分组：每组独立显示小计与“去结算” */
    groups: (state): CartGroup[] => {
      const map = new Map<string, CartGroup>()
      for (const item of state.items) {
        let group = map.get(item.shopId)
        if (!group) {
          group = {
            shopId: item.shopId,
            shopName: item.shopName || '',
            items: [],
            selectedCount: 0,
            selectedAmount: 0
          }
          map.set(item.shopId, group)
        }
        group.items.push(item)
        if (item.selected === 1) {
          group.selectedCount += 1
          group.selectedAmount += (item.price || 0) * item.quantity
        }
      }
      return Array.from(map.values())
    }
  },

  actions: {
    async refresh() {
      this.loading = true
      try {
        this.items = await listCart()
      } finally {
        this.loading = false
      }
    },

    clearLocal() {
      this.items = []
    }
  }
})
