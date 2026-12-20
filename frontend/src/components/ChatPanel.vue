<template>
  <div class="chat-panel" :style="height ? { height } : undefined">
    <header class="chat-head">
      <div class="chat-title">{{ title }}</div>
      <div v-if="subtitle" class="chat-sub">{{ subtitle }}</div>
      <el-button
        v-if="supportAction"
        class="chat-action"
        size="small"
        :loading="supportLoading"
        @click="onSupportAction"
      >
        {{ isAdmin ? '客服介入' : '申请客服介入' }}
      </el-button>
    </header>

    <div ref="listRef" class="msg-list">
      <el-empty v-if="!messages.length" description="还没有消息，发一句试试" :image-size="70" />
      <div
        v-for="msg in messages"
        :key="msg.id"
        class="msg"
        :class="{ mine: isMine(msg), system: msg.msgType === 3 }"
      >
        <div class="avatar" :class="msg.fromRole?.toLowerCase()">{{ avatarText(msg) }}</div>
        <div class="bubble-wrap">
          <div class="meta">
            <span>{{ nameOf(msg) }}</span>
            <span class="time">{{ timeText(msg.createTime) }}</span>
            <span v-if="isMine(msg) && canRecall(msg)" class="recall" @click="onRecall(msg)">
              撤回
            </span>
          </div>
          <div v-if="msg.recalled === 1" class="bubble recalled">
            {{ isMine(msg) ? '你撤回了一条消息' : '对方撤回了一条消息' }}
          </div>
          <div v-else-if="msg.msgType === 3" class="bubble bubble-system">{{ msg.content }}</div>
          <div v-else-if="msg.msgType === 2" class="bubble bubble-img">
            <el-image
              :src="fileDownloadUrl(msg.content)"
              fit="cover"
              :preview-src-list="[fileDownloadUrl(msg.content)]"
              preview-teleported
            />
          </div>
          <div v-else class="bubble">{{ msg.content }}</div>
          <div v-if="isMine(msg)" class="read-state">
            {{ msg.readByOther ? '已读' : '未读' }}
          </div>
        </div>
      </div>
    </div>

    <div v-if="quickPhrases.length" class="quick">
      <button v-for="q in quickPhrases" :key="q" class="quick-item" @click="content = q">
        {{ q }}
      </button>
    </div>

    <footer class="input-row">
      <input
        ref="fileInput"
        type="file"
        accept="image/*"
        class="hidden-file"
        @change="onPickImage"
      />
      <el-button :loading="uploading" title="发送图片" @click="fileInput?.click()">🖼</el-button>
      <el-input
        v-model="content"
        type="textarea"
        :rows="2"
        maxlength="500"
        show-word-limit
        resize="none"
        :placeholder="placeholder"
        @keydown.enter.exact.prevent="send"
      />
      <el-button type="primary" :loading="sending" @click="send">发送</el-button>
    </footer>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'

import {
  interveneOrderRoom,
  listMessages,
  markRoomRead,
  recallMessage,
  requestSupport,
  sendMessage,
  type ChatMessage
} from '@/api/chat'
import { useUserStore } from '@/store/user'
import { smartUpload, fileDownloadUrl } from '@/api/file'
import { OrderSocket } from '@/utils/websocket'

const props = withDefaults(
  defineProps<{
    roomId: string
    title?: string
    subtitle?: string
    height?: string
    placeholder?: string
    quickPhrases?: string[]
    /** 订单群聊里显示客服介入按钮：顾客/商家/骑手申请，客服直接介入 */
    supportAction?: boolean
  }>(),
  {
    title: '聊天',
    subtitle: '',
    height: '',
    placeholder: '输入消息，Enter 发送',
    quickPhrases: () => [],
    supportAction: false
  }
)

const userStore = useUserStore()
const isAdmin = computed(() => userStore.role === 'ADMIN')
const supportLoading = ref(false)

/** 客服动作：顾客/商家/骑手申请介入，客服本人则直接介入 */
async function onSupportAction() {
  if (!props.roomId) {
    return
  }
  supportLoading.value = true
  try {
    if (isAdmin.value) {
      await interveneOrderRoom(props.roomId)
      ElMessage.success('已介入，群内会提示客服进群')
    } else {
      await requestSupport(props.roomId)
      ElMessage.success('已申请客服介入，客服会尽快进群')
    }
  } catch {
    // 拦截器已提示
  } finally {
    supportLoading.value = false
  }
}

const USER_ID_KEY = 'CAMPUS_USER_ID'
const myUserId = sessionStorage.getItem(USER_ID_KEY) || ''

const messages = ref<ChatMessage[]>([])
const content = ref('')
const sending = ref(false)
const uploading = ref(false)
const listRef = ref<HTMLElement | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)
let socket: OrderSocket | null = null
let readTimer: ReturnType<typeof setInterval> | null = null

/** 断网时暂存未发出的消息，连接恢复后自动补发（按房间隔离） */
const PENDING_KEY = 'campus_chat_pending'
const PENDING_MAX = 50
let flushing = false

interface PendingItem {
  roomId: string
  content: string
  msgType: number
}

function readPending(): PendingItem[] {
  try {
    const raw = sessionStorage.getItem(PENDING_KEY)
    const list = raw ? JSON.parse(raw) : []
    return Array.isArray(list) ? list : []
  } catch {
    return []
  }
}

function writePending(list: PendingItem[]) {
  try {
    // 只保留最近 PENDING_MAX 条，避免离线太久把本地存储塞满
    sessionStorage.setItem(PENDING_KEY, JSON.stringify(list.slice(-PENDING_MAX)))
  } catch {
    // 本地存储不可用（隐私模式）时忽略，不影响正常发送
  }
}

function enqueuePending(content: string, msgType = 1) {
  const list = readPending()
  list.push({ roomId: props.roomId, content, msgType })
  writePending(list)
}

/** 按提交顺序补发本房间的暂存消息；仍发不出去就留在队列里等下次重连 */
async function flushPending() {
  if (!props.roomId || flushing) {
    return
  }
  flushing = true
  try {
    for (;;) {
      const list = readPending()
      const item = list.find((x) => x.roomId === props.roomId)
      if (!item) {
        return
      }
      try {
        const saved = await sendMessage(item.roomId, item.content, item.msgType)
        append(saved)
      } catch {
        return
      }
      writePending(list.filter((x) => x !== item))
    }
  } finally {
    flushing = false
  }
}

/** 重连后只拉增量（用最后一条消息 ID 作锚点），不重复拉整段历史 */
async function syncNew() {
  const last = messages.value[messages.value.length - 1]
  if (!props.roomId || !last) {
    return
  }
  try {
    const list = await listMessages(props.roomId, last.id)
    list.forEach((m) => append(m))
  } catch {
    // 增量失败不打断用户，等下次重连再补
  }
}

const ROLE_TEXT: Record<string, string> = {
  STUDENT: '学生',
  MERCHANT: '商户',
  RIDER: '骑手',
  ADMIN: '客服',
  SYSTEM: '系统'
}

function isMine(msg: ChatMessage) {
  return !!myUserId && msg.fromUserId === myUserId
}

function nameOf(msg: ChatMessage) {
  // 后端发送时落的名字快照优先，拿不到再退回按角色显示
  if (msg.fromUserName) {
    return msg.fromUserName
  }
  if (msg.fromRole === 'SYSTEM') {
    return '系统'
  }
  return ROLE_TEXT[msg.fromRole] || msg.fromRole
}

function avatarText(msg: ChatMessage) {
  return (ROLE_TEXT[msg.fromRole] || '?').slice(0, 1)
}

function timeText(value: string) {
  if (!value) {
    return ''
  }
  return value.replace('T', ' ').slice(5, 16)
}

/** 自己发的、2 分钟内、未撤回的消息可撤回 */
function canRecall(msg: ChatMessage) {
  if (!isMine(msg) || msg.recalled === 1 || !msg.createTime) {
    return false
  }
  return Date.now() - new Date(msg.createTime).getTime() < 2 * 60 * 1000
}

async function onRecall(msg: ChatMessage) {
  try {
    await recallMessage(props.roomId, msg.id)
    msg.recalled = 1
  } catch {
    // 拦截器已提示（超过 2 分钟等）
  }
}

function scrollToBottom() {
  nextTick(() => {
    if (listRef.value) {
      listRef.value.scrollTop = listRef.value.scrollHeight
    }
  })
}

function append(msg: ChatMessage) {
  if (!msg || msg.orderId !== props.roomId) {
    return
  }
  if (messages.value.some((item) => item.id === msg.id)) {
    return
  }
  messages.value.push(msg)
  scrollToBottom()
  // 正在看这个会话，收到消息即视为已读
  if (msg.fromUserId !== myUserId) {
    markRoomRead(props.roomId).catch(() => undefined)
  }
}

async function load() {
  if (!props.roomId) {
    return
  }
  try {
    messages.value = await listMessages(props.roomId)
    // 兜底去重（历史里可能有重复）
    const seen = new Set<string>()
    messages.value = messages.value.filter((m) => {
      if (seen.has(m.id)) {
        return false
      }
      seen.add(m.id)
      return true
    })
    scrollToBottom()
    markRoomRead(props.roomId).catch(() => undefined)
  } catch {
    // 未登录/无权查看时后端返回 403，拦截器已提示
  }
}

async function send() {
  const text = content.value.trim()
  if (!text || !props.roomId) {
    return
  }
  if (text.length > 500) {
    ElMessage.warning('消息不能超过 500 字')
    return
  }
  sending.value = true
  try {
    const sent = socket?.send('CHAT', { orderId: props.roomId, content: text })
    if (!sent) {
      const saved = await sendMessage(props.roomId, text)
      append(saved)
    }
    content.value = ''
  } catch {
    // 断网或后端不可用：先落本地队列，连接恢复后自动补发，避免消息丢失
    enqueuePending(text)
    ElMessage.warning('网络不可用，消息已暂存，恢复后自动发送')
  } finally {
    sending.value = false
  }
}

async function sendImage(fileId: string) {
  try {
    const sent = socket?.send('CHAT', { orderId: props.roomId, content: fileId, msgType: 2 })
    if (!sent) {
      const saved = await sendMessage(props.roomId, fileId, 2)
      append(saved)
    }
  } catch {
    enqueuePending(fileId, 2)
    ElMessage.warning('网络不可用，图片已暂存，恢复后自动发送')
  }
}

async function onPickImage(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) {
    return
  }
  if (!file.type.startsWith('image/')) {
    ElMessage.warning('只能发送图片')
    return
  }
  if (file.size > 100 * 1024 * 1024) {
    ElMessage.warning('图片不能超过 100MB')
    return
  }
  uploading.value = true
  try {
    const [item] = await smartUpload([file])
    if (!item?.success || !item.fileId) {
      ElMessage.error(item?.message || '图片上传失败')
      return
    }
    await sendImage(item.fileId)
  } catch {
    ElMessage.error('图片上传失败')
  } finally {
    uploading.value = false
  }
}

/** 只刷新“已读/未读”标记，不改动列表内容 */
async function refreshReadStates() {
  if (!props.roomId) {
    return
  }
  try {
    const list = await listMessages(props.roomId)
    const map = new Map(list.map((m) => [m.id, m.readByOther]))
    messages.value.forEach((m) => {
      if (map.has(m.id)) {
        m.readByOther = map.get(m.id)
      }
    })
  } catch {
    // 忽略刷新失败
  }
}

function connect() {
  socket = new OrderSocket()
  socket.on('CHAT', (data: ChatMessage) => {
    // 自己发的消息由服务端回显，统一追加
    append(data)
  })
  socket.on('CHAT_ERROR', (data: { message?: string }) => {
    ElMessage.warning(data?.message || '消息发送失败')
  })
  socket.on('OPEN', () => {
    // 重连成功：先补拉断线期间的消息，再补发本地暂存的消息
    syncNew().then(flushPending)
  })
  socket.on('CHAT_RECALL', (data: { messageId: string }) => {
    const target = messages.value.find((m) => m.id === data?.messageId)
    if (target) {
      target.recalled = 1
    }
  })
  socket.connect()
}

onMounted(() => {
  load()
  connect()
  flushPending()
  readTimer = setInterval(refreshReadStates, 10000)
})

watch(
  () => props.roomId,
  () => {
    messages.value = []
    load()
  }
)

onUnmounted(() => {
  if (readTimer) {
    clearInterval(readTimer)
    readTimer = null
  }
  socket?.close()
  socket = null
})
</script>

<style scoped>
.chat-panel {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 420px;
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 16px;
  overflow: hidden;
}
.chat-head {
  position: relative;
  padding: 14px 18px;
  border-bottom: 1px solid #eef0f3;
  background: #fff;
}
.chat-title {
  font-size: 16px;
  font-weight: 700;
}
.chat-action {
  position: absolute;
  top: 12px;
  right: 14px;
}
.chat-sub {
  margin-top: 3px;
  color: #9aa0a6;
  font-size: 12px;
}
.msg-list {
  flex: 1;
  overflow-y: auto;
  padding: 18px;
  background: #f7f8fa;
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.msg {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}
.msg.mine {
  flex-direction: row-reverse;
}
.avatar {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  background: #e8eefc;
  color: #2f6bff;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 13px;
  font-weight: 700;
  flex-shrink: 0;
}
.avatar.admin {
  background: #fff1e6;
  color: #ff7a1a;
}
.bubble-wrap {
  max-width: 70%;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.msg.mine .bubble-wrap {
  align-items: flex-end;
}
.meta {
  display: flex;
  gap: 8px;
  color: #9aa0a6;
  font-size: 12px;
}
.bubble {
  padding: 10px 14px;
  border-radius: 12px;
  background: #fff;
  border: 1px solid #eef0f3;
  font-size: 14px;
  line-height: 1.55;
  word-break: break-word;
  white-space: pre-wrap;
}
.msg.mine .bubble {
  background: #2f6bff;
  border-color: #2f6bff;
  color: #fff;
}
.bubble-img {
  padding: 4px;
  background: #fff;
  border: 1px solid #eef0f3;
}
.msg.mine .bubble-img {
  background: #fff;
  border-color: #eef0f3;
}
.bubble-img :deep(img) {
  display: block;
  max-width: 220px;
  max-height: 220px;
  border-radius: 8px;
}
.hidden-file {
  display: none;
}
.read-state {
  font-size: 12px;
  color: var(--text-muted);
}
.recall {
  color: #9aa0a6;
  font-size: 12px;
  cursor: pointer;
}
.recall:hover {
  color: #ff4d4f;
}
.bubble.recalled {
  background: transparent;
  border-style: dashed;
  color: #9aa0a6;
  font-size: 12px;
}
.msg.mine .bubble.recalled {
  background: transparent;
  border-color: #e5e9f2;
  color: #9aa0a6;
}
.quick {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 14px 0;
  border-top: 1px solid #f2f4f7;
  background: #fff;
}
.quick-item {
  border: 1px solid #e5e9f2;
  background: #f8fafc;
  color: #4b5563;
  border-radius: 999px;
  padding: 5px 12px;
  font-size: 12px;
  cursor: pointer;
}
.quick-item:hover {
  border-color: #c7d7ff;
  color: #2f6bff;
}
.input-row {
  display: flex;
  align-items: flex-end;
  gap: 10px;
  padding: 12px 14px 14px;
  background: #fff;
}
.input-row :deep(.el-textarea) {
  flex: 1;
}
.msg.system {
  justify-content: center;
}
.msg.system .avatar,
.msg.system .meta,
.msg.system .read-state {
  display: none;
}
.msg.system .bubble-wrap {
  max-width: 88%;
}
.bubble-system {
  background: transparent;
  color: #8a8f99;
  font-size: 12px;
  padding: 2px 10px;
  text-align: center;
}
</style>
