<template>
  <el-drawer
    v-model="visible"
    :title="title"
    size="440px"
    destroy-on-close
    class="order-chat-drawer"
  >
    <ChatPanel
      v-if="visible"
      :room-id="orderId"
      :title="title"
      subtitle="订单群聊 · 学生 / 商家 / 骑手 / 客服同群"
      height="calc(100vh - 120px)"
      :quick-phrases="quickPhrases"
      support-action
    />
  </el-drawer>
</template>

<script setup lang="ts">
import { computed } from 'vue'

import ChatPanel from '@/components/ChatPanel.vue'
import { useUserStore } from '@/store/user'

withDefaults(
  defineProps<{
    orderId: string
    title?: string
  }>(),
  { title: '订单沟通' }
)

const visible = defineModel<boolean>({ required: true })
const userStore = useUserStore()

/**
 * 快捷用语按「当前登录端」区分：
 * 学生问出餐/送达，商户答出餐进度，骑手说取餐/送到。
 */
const QUICK_PHRASES: Record<string, string[]> = {
  STUDENT: ['请问什么时候出餐？', '我的餐到哪了？', '少放辣，谢谢', '放宿舍楼下即可'],
  MERCHANT: ['收到，马上为您准备', '预计 15 分钟出餐', '餐已出，骑手正在取餐', '抱歉，这道菜今天售罄'],
  RIDER: ['您好，我已取餐，马上为您配送', '已到楼下，请下来取餐', '稍等，正在路上', '餐已放至指定位置'],
  ADMIN: ['您好，请问遇到什么问题？', '稍等，我帮您查一下', '已为您处理', '感谢您的反馈']
}

const quickPhrases = computed(
  () => QUICK_PHRASES[userStore.currentPortal] || QUICK_PHRASES.STUDENT
)
</script>

<style scoped>
.order-chat-drawer :deep(.el-drawer__body) {
  padding: 0 12px 12px;
}
</style>
