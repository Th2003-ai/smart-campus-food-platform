<template>
  <div class="page messages">
    <aside class="side">
      <h2>消息</h2>
      <div class="contact active">
        <div class="avatar">🎧</div>
        <div class="contact-body">
          <div class="name">在线客服</div>
          <div class="desc">订单、退款、配送问题</div>
        </div>
      </div>
      <div class="contact" @click="router.push('/student/orders')">
        <div class="avatar">📋</div>
        <div class="contact-body">
          <div class="name">订单沟通</div>
          <div class="desc">在订单页联系商家 / 骑手</div>
        </div>
      </div>
      <div class="tip">客服在线时间 08:00 - 22:00</div>
    </aside>

    <div v-if="roomId" class="chat-col">
      <div class="support-bar">
        <span>在线客服</span>
        <span v-if="score" class="rated">已评价：{{ '★'.repeat(Number(score)) }}</span>
        <el-button v-else size="small" type="primary" plain @click="rateVisible = true">
          评价服务
        </el-button>
      </div>
      <ChatPanel
        :room-id="roomId"
        title="在线客服"
        subtitle="人工客服 · 通常 1 分钟内回复"
        height="calc(100vh - 200px)"
        :quick-phrases="quickPhrases"
      />
    </div>
    <div v-else class="loading">
      <el-skeleton :rows="6" animated />
    </div>

    <el-dialog v-model="rateVisible" title="评价客服服务" width="380px">
      <div class="rate-row">
        <span>满意度</span>
        <el-rate v-model="rateValue" :max="5" show-score />
      </div>
      <el-input
        v-model="rateComment"
        type="textarea"
        :rows="3"
        maxlength="200"
        show-word-limit
        placeholder="说说这次服务的感受（选填）"
      />
      <template #footer>
        <el-button @click="rateVisible = false">取消</el-button>
        <el-button type="primary" :loading="rating" @click="submitRate">提交评价</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'

import { mySupportRoom, rateSupport } from '@/api/chat'
import ChatPanel from '@/components/ChatPanel.vue'

const router = useRouter()
const roomId = ref('')
const score = ref<number | null>(null)

/* 满意度评价 */
const rateVisible = ref(false)
const rateValue = ref(5)
const rateComment = ref('')
const rating = ref(false)

const quickPhrases = ['我的订单到哪了？', '可以少放辣吗？', '怎么申请退款？', '谢谢']

async function loadInfo() {
  try {
    const res = await mySupportRoom()
    roomId.value = res.roomId
    score.value = res.score ?? null
  } catch {
    // 拦截器已提示
  }
}

async function submitRate() {
  if (!roomId.value) {
    return
  }
  rating.value = true
  try {
    await rateSupport(roomId.value, rateValue.value, rateComment.value)
    score.value = rateValue.value
    rateVisible.value = false
    ElMessage.success('感谢你的评价')
  } catch {
    // 拦截器已提示（重复评价等）
  } finally {
    rating.value = false
  }
}

onMounted(loadInfo)
</script>

<style scoped>
.messages {
  display: grid;
  grid-template-columns: 260px 1fr;
  gap: 16px;
  height: calc(100vh - 100px);
}
.side {
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 16px;
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.side h2 {
  margin: 0 0 8px;
  font-size: 18px;
}
.contact {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px;
  border-radius: 12px;
  cursor: pointer;
}
.contact:hover {
  background: #f5f7fb;
}
.contact.active {
  background: #eef3ff;
}
.avatar {
  width: 38px;
  height: 38px;
  border-radius: 50%;
  background: #f2f5fb;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
}
.name {
  font-weight: 600;
  font-size: 14px;
}
.desc {
  margin-top: 2px;
  color: #9aa0a6;
  font-size: 12px;
}
.tip {
  margin-top: auto;
  color: #9aa0a6;
  font-size: 12px;
  line-height: 1.6;
}
.loading {
  background: #fff;
  border-radius: 16px;
  padding: 20px;
}
.chat-col {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
}
.support-bar {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 10px 14px;
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 12px;
  font-size: 13px;
  color: #4b5563;
}
.support-bar .rated {
  color: #ff8f1f;
}
.support-bar .el-button {
  margin-left: auto;
}
.rate-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
  color: #4b5563;
  font-size: 14px;
}
@media (max-width: 900px) {
  .messages {
    grid-template-columns: 1fr;
    height: auto;
  }
  .side {
    display: none;
  }
}
</style>
