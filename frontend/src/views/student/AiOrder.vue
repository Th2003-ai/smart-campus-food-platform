<template>
  <div class="page ai-page">
    <section class="ai-main">
      <el-card shadow="never" class="ai-card">
        <template #header>
          <div class="header">
            <div class="header-title">
              <span class="dot"></span>
              <span>AI 点餐</span>
              <span class="text-muted">说说想吃什么，我从在售菜品里帮你挑</span>
            </div>
            <el-button text type="primary" @click="onReset">重新开始</el-button>
          </div>
        </template>

        <div ref="chatBox" class="chat">
          <div v-if="messages.length === 1" class="starters">
            <div class="starters-title">试试这样说</div>
            <div class="starters-grid">
              <button v-for="s in starters" :key="s.text" class="starter" @click="useStarter(s.text)">
                <span class="starter-emoji">{{ s.emoji }}</span>
                <span class="starter-text">{{ s.text }}</span>
                <span class="starter-sub">{{ s.sub }}</span>
              </button>
            </div>
          </div>
          <div v-for="(m, i) in messages" :key="i" class="msg" :class="m.role">
            <div class="bubble">
              <div class="text">{{ m.text }}</div>
              <div v-if="m.conditions?.length" class="conditions">
                <el-tag v-for="c in m.conditions" :key="c" size="small" type="info">{{ c }}</el-tag>
              </div>
              <div v-if="m.fallback" class="fallback text-muted">AI 理解暂不可用，已按关键词为你推荐</div>
              <div v-if="m.dishes?.length" class="dishes">
                <div v-for="d in m.dishes" :key="d.id" class="dish-card">
                  <div class="thumb">
                    <el-image :src="dishCover(d)" fit="cover" class="thumb-img">
                      <template #error><div class="thumb-placeholder">🍽</div></template>
                    </el-image>
                  </div>
                  <div class="dish-info">
                    <div class="dish-name" :title="d.dishName">{{ d.dishName }}</div>
                    <div class="text-muted">
                      ¥{{ money(d.price) }} · 月售 {{ d.monthlySales ?? 0 }}
                    </div>
                  </div>
                  <div class="dish-actions">
                    <el-button
                      size="small"
                      type="primary"
                      :disabled="(d.stock ?? 0) <= 0"
                      @click="onAdd(d)"
                    >
                      加购
                    </el-button>
                    <el-button size="small" text type="primary" @click="router.push(`/student/dish/${d.id}?from=ai`)">
                      详情
                    </el-button>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </div>

        <div class="input-row">
          <el-input
            v-model="message"
            type="textarea"
            :rows="2"
            resize="none"
            placeholder="例如：20 块以内、不辣、要有肉；也可以补充「再来个喝的」"
            @keyup.ctrl.enter="onSend"
          />
          <el-button type="primary" :loading="loading" class="send-btn" @click="onSend">发送</el-button>
        </div>
        <div class="hint text-muted">
          Ctrl + Enter 发送。AI 只从在售菜品中挑选，忌口与过敏原会被二次过滤。
        </div>
      </el-card>
    </section>

    <aside class="ai-side">
      <el-card shadow="never" class="side-card">
        <template #header><span class="side-title">想吃什么？点一下试试</span></template>
        <div class="chips">
          <button v-for="c in quickChips" :key="c" class="chip" @click="useChip(c)">{{ c }}</button>
        </div>
      </el-card>

      <el-card shadow="never" class="side-card">
        <template #header><span class="side-title">本次筛选条件</span></template>
        <div v-if="latestConditions.length" class="cond-list">
          <div v-for="c in latestConditions" :key="c.key" class="cond-row">
            <span class="cond-key">{{ c.key }}</span>
            <span class="cond-val">{{ c.value }}</span>
          </div>
        </div>
        <div v-else class="text-muted empty">还没提需求，随便说一句就行</div>
      </el-card>

      <el-card shadow="never" class="side-card">
        <template #header>
          <div class="side-head">
            <span class="side-title">已加购</span>
            <el-button text type="primary" size="small" @click="router.push('/student/cart')">
              去结算
            </el-button>
          </div>
        </template>
        <div v-if="cartStore.items.length" class="cart-list">
          <div v-for="item in cartStore.items" :key="item.id" class="cart-row">
            <span class="cart-name" :title="item.dishName">{{ item.dishName }}</span>
            <span class="cart-qty">×{{ item.quantity }}</span>
            <span class="cart-amount">¥{{ money((item.price ?? 0) * item.quantity) }}</span>
          </div>
          <div class="cart-total">
            <span>合计</span>
            <strong>¥{{ money(cartTotal) }}</strong>
          </div>
        </div>
        <div v-else class="text-muted empty">加购的菜会出现在这里</div>
      </el-card>

      <div class="tip-box">
        <div class="tip-title">小提示</div>
        <ul>
          <li>直接说菜名，比如「我就要回锅肉」，不会因为减脂档案被拒。</li>
          <li>加口味/预算更快：<em>不辣、20 块以内、要有肉</em>。</li>
          <li>忌口和过敏原始终生效，含忌口的菜不会被推荐。</li>
        </ul>
      </div>
    </aside>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onActivated, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'

import { aiOrder, streamAiOrder } from '@/api/ai'
import { addToCart } from '@/api/cart'
import type { Dish } from '@/api/dish'
import { useCartStore } from '@/store/cart'
import { money } from '@/utils/dict'
import { dishCover } from '@/utils/image'

defineOptions({ name: 'StudentAiOrder' })

interface ChatMessage {
  role: 'user' | 'ai'
  text: string
  dishes?: Dish[]
  conditions?: string[]
  fallback?: boolean
}

const CONDITION_LABEL: Record<string, string> = {
  taste: '口味',
  budget: '预算',
  category: '分类',
  avoid: '忌口'
}

const quickChips = ['来点辣的', '不辣', '20 块以内', '要有肉', '清淡点', '加个饮料']

const starters = [
  { emoji: '🌶️', text: '来点辣的硬菜，30 块以内', sub: '口味 + 预算' },
  { emoji: '🥗', text: '清淡点，减脂能吃的主食', sub: '清淡 + 减脂' },
  { emoji: '🍗', text: '我就要回锅肉', sub: '直接点名' },
  { emoji: '🥤', text: '来份盖饭，再加个喝的', sub: '主食 + 饮品' }
]

const router = useRouter()
const cartStore = useCartStore()

const message = ref('')
const loading = ref(false)
const sessionId = ref('')
const chatBox = ref<HTMLElement>()
const latestConditions = ref<{ key: string; value: string }[]>([])
const messages = ref<ChatMessage[]>([
  { role: 'ai', text: '你好，想吃点什么？可以直接描述口味、预算或想吃的食材。' }
])

const cartTotal = computed(() =>
  cartStore.items.reduce((sum, item) => sum + (item.price ?? 0) * item.quantity, 0)
)

function toConditionRows(conditions?: Record<string, string>) {
  return Object.entries(conditions || {})
    .filter(([, v]) => v && v !== '无')
    .map(([k, v]) => ({ key: CONDITION_LABEL[k] || k, value: v }))
}

function useChip(text: string) {
  message.value = message.value ? `${message.value}，${text}` : text
}

/** 引导卡片：填入并直接发送 */
function useStarter(text: string) {
  message.value = text
  onSend()
}

function scrollToBottom() {
  nextTick(() => {
    const el = chatBox.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

async function onSend() {
  const text = message.value.trim()
  if (!text || loading.value) return
  messages.value.push({ role: 'user', text })
  message.value = ''
  loading.value = true
  scrollToBottom()

  // 先占位一条 AI 气泡：模型吐出的推荐语逐字追加，菜品等 done 事件到了再补
  const answer = reactive<ChatMessage>({ role: 'ai', text: '' })
  messages.value.push(answer)

  try {
    await streamAiOrder(
      { message: text, sessionId: sessionId.value || undefined, limit: 6 },
      {
        onDelta: (delta) => {
          answer.text += delta
          scrollToBottom()
        },
        onDone: (data) => {
          sessionId.value = String(data.sessionId || sessionId.value)
          answer.text = String(data.reply || answer.text || '为你推荐以下菜品')
          answer.dishes = (data.dishes as Dish[]) || []
          const rows = toConditionRows(data.conditions as Record<string, string>)
          answer.conditions = rows.map((c) => `${c.key}：${c.value}`)
          latestConditions.value = rows
          answer.fallback = !!data.fallback
          scrollToBottom()
        },
        onError: (msg) => {
          answer.text = msg
        }
      }
    )
    if (!answer.text) {
      answer.text = '为你推荐以下菜品'
    }
  } catch {
    // 流式失败退回普通接口
    try {
      const res = await aiOrder({ message: text, sessionId: sessionId.value || undefined, limit: 6 })
      sessionId.value = res.sessionId || sessionId.value
      answer.text = res.reply || '为你推荐以下菜品'
      answer.dishes = (res.dishes as Dish[]) || []
      const rows = toConditionRows(res.conditions)
      answer.conditions = rows.map((c) => `${c.key}：${c.value}`)
      latestConditions.value = rows
      answer.fallback = !!res.fallback
    } catch {
      answer.text = 'AI 服务暂时不可用，请稍后再试'
    }
  } finally {
    loading.value = false
    scrollToBottom()
  }
}

async function onAdd(dish: Dish) {
  try {
    await addToCart({ dishId: dish.id, quantity: 1 })
    ElMessage.success(`已加入购物车：${dish.dishName}`)
    await cartStore.refresh()
  } catch {
    // 同店约束等业务错误由拦截器提示
  }
}

function onReset() {
  messages.value = [{ role: 'ai', text: '你好，想吃点什么？可以直接描述口味、预算或想吃的食材。' }]
  sessionId.value = ''
  latestConditions.value = []
}

onMounted(() => {
  cartStore.refresh()
})

// KeepAlive 缓存后再次进入：购物车可能已变化，刷新一下并滚回底部
onActivated(() => {
  cartStore.refresh()
  scrollToBottom()
})
</script>

<style scoped>
/* 两栏：左侧对话 + 右侧辅助栏，铺满视口宽度，避免右侧大片留白 */
.ai-page {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 16px;
  align-items: start;
}

.ai-main {
  min-width: 0;
}

.ai-card :deep(.el-card__body) {
  display: flex;
  flex-direction: column;
}

.header,
.header-title,
.side-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.header {
  justify-content: space-between;
}

.header-title {
  font-weight: 600;
}

.header-title .text-muted {
  font-weight: 400;
  font-size: 12px;
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #36c07e;
  box-shadow: 0 0 0 3px rgba(54, 192, 126, 0.16);
}

.chat {
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: calc(100vh - 300px);
  min-height: 420px;
  overflow-y: auto;
  padding: 4px 6px 4px 4px;
}

.msg {
  display: flex;
}

/* 空状态引导：直接把页面撑起来，避免一开始大片空白 */
.starters {
  padding: 8px 4px 12px;
}

.starters-title {
  font-size: 13px;
  color: #909399;
  margin-bottom: 10px;
}

.starters-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 10px;
}

.starter {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  text-align: left;
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 12px;
  padding: 14px 16px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.starter:hover {
  border-color: var(--el-color-primary-light-5);
  background: var(--el-color-primary-light-9);
  transform: translateY(-1px);
}

.starter-emoji {
  font-size: 18px;
}

.starter-text {
  font-size: 14px;
  color: #303133;
  font-weight: 500;
}

.starter-sub {
  font-size: 12px;
  color: #a8abb2;
}

.msg.user {
  justify-content: flex-end;
}

.bubble {
  max-width: 88%;
  background: #f5f7fa;
  border-radius: 10px;
  padding: 10px 14px;
}

.msg.user .bubble {
  background: #ecf5ff;
  max-width: 70%;
}

.text {
  line-height: 1.6;
  white-space: pre-wrap;
}

.conditions {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 6px;
}

.fallback {
  margin-top: 6px;
  font-size: 12px;
}

/* 菜品卡片按宽度自适应多列，宽屏不再是一条细长列表 */
.dishes {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: 10px;
  margin-top: 12px;
}

.dish-card {
  display: flex;
  align-items: center;
  gap: 10px;
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 10px;
  padding: 10px;
  transition: box-shadow 0.15s ease, transform 0.15s ease;
}

.dish-card:hover {
  box-shadow: 0 6px 18px rgba(31, 45, 61, 0.08);
  transform: translateY(-1px);
}

.thumb {
  width: 56px;
  height: 56px;
  border-radius: 8px;
  overflow: hidden;
  background: #f5f7fa;
  flex-shrink: 0;
}

.thumb-img {
  width: 100%;
  height: 100%;
}

.thumb-placeholder {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.dish-info {
  flex: 1;
  min-width: 0;
}

.dish-name {
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dish-actions {
  display: flex;
  gap: 4px;
  flex-shrink: 0;
}

.input-row {
  display: flex;
  gap: 10px;
  margin-top: 14px;
  align-items: flex-end;
}

.send-btn {
  height: 56px;
  width: 84px;
}

.hint {
  margin-top: 8px;
  font-size: 12px;
}

.text-muted {
  color: #909399;
  font-size: 12px;
}

/* ---------- 右侧辅助栏 ---------- */
.ai-side {
  display: flex;
  flex-direction: column;
  gap: 12px;
  position: sticky;
  top: 12px;
}

.side-card :deep(.el-card__header) {
  padding: 12px 16px;
}

.side-card :deep(.el-card__body) {
  padding: 12px 16px;
}

.side-title {
  font-weight: 600;
  font-size: 14px;
}

.chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.chip {
  border: 1px solid #dcdfe6;
  background: #fff;
  color: #606266;
  border-radius: 999px;
  padding: 5px 12px;
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.chip:hover {
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.cond-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.cond-row {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  font-size: 13px;
}

.cond-key {
  color: #909399;
  flex-shrink: 0;
}

.cond-val {
  color: #303133;
  text-align: right;
  word-break: break-all;
}

.cart-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.cart-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.cart-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cart-qty {
  color: #909399;
}

.cart-amount {
  color: #303133;
  font-weight: 600;
  width: 62px;
  text-align: right;
}

.cart-total {
  display: flex;
  justify-content: space-between;
  align-items: center;
  border-top: 1px dashed #ebeef5;
  padding-top: 10px;
  margin-top: 4px;
  font-size: 13px;
}

.cart-total strong {
  color: #f56c6c;
  font-size: 16px;
}

.empty {
  padding: 6px 0;
}

.tip-box {
  background: #f7f9fc;
  border: 1px solid #ebeef5;
  border-radius: 10px;
  padding: 12px 14px;
  font-size: 12px;
  color: #606266;
}

.tip-title {
  font-weight: 600;
  margin-bottom: 6px;
  color: #303133;
}

.tip-box ul {
  margin: 0;
  padding-left: 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  line-height: 1.6;
}

.tip-box em {
  font-style: normal;
  color: var(--el-color-primary);
}

@media (max-width: 1180px) {
  .ai-page {
    grid-template-columns: minmax(0, 1fr);
  }

  .ai-side {
    position: static;
  }

  .chat {
    height: auto;
    max-height: 60vh;
  }
}
</style>
