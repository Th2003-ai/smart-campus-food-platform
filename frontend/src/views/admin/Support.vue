<template>
  <div class="page support">
    <aside class="sessions">
      <header class="sessions-head">
        <span>客服会话</span>
        <el-button link type="primary" size="small" @click="load">刷新</el-button>
      </header>
      <el-empty v-if="!loading && !rooms.length" description="暂无会话" :image-size="70" />
      <div v-else v-loading="loading" class="session-list">
        <div
          v-for="item in rooms"
          :key="item.roomId"
          class="session"
          :class="{ active: current?.roomId === item.roomId }"
          @click="select(item)"
        >
          <div class="session-main">
            <div class="session-name">
              {{ item.nickname || item.username }}
              <span v-if="unreadMap[item.roomId]" class="session-badge">
                {{ unreadMap[item.roomId] }}
              </span>
            </div>
            <div class="session-last">{{ item.lastContent }}</div>
          </div>
          <div class="session-time">{{ timeText(item.lastTime) }}</div>
        </div>
      </div>
    </aside>

    <div v-if="current" class="chat-col">
      <div class="chat-toolbar">
        <span class="assignee">
          负责人：<b>{{ current.assigneeName || '未分配' }}</b>
        </span>
        <span v-if="current.score" class="rating">
          满意度：{{ '★'.repeat(Number(current.score)) }}
        </span>
        <el-button size="small" @click="openTransfer">转接会话</el-button>
      </div>
      <ChatPanel
        :key="current.roomId"
        :room-id="current.roomId"
        :title="`客服 · ${current.nickname || current.username}`"
        :subtitle="`账号 ${current.username}`"
        height="calc(100vh - 205px)"
        :quick-phrases="quickPhrases"
      />
    </div>
    <div v-else class="placeholder">
      <div class="placeholder-icon">💬</div>
      <div>选择左侧会话开始回复</div>
      <div class="hint">用户在学生端「消息 → 在线客服」发来的消息会出现在这里</div>
    </div>

    <el-dialog v-model="transferVisible" title="转接会话" width="380px">
      <el-select v-model="transferTo" placeholder="选择接手的管理员" style="width: 100%">
        <el-option
          v-for="admin in admins"
          :key="admin.id"
          :label="admin.nickname || admin.username"
          :value="admin.id"
        />
      </el-select>
      <template #footer>
        <el-button @click="transferVisible = false">取消</el-button>
        <el-button type="primary" :loading="transferring" @click="confirmTransfer">确认转接</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ElMessage } from 'element-plus'
import { onMounted, onUnmounted, ref } from 'vue'

import {
  listSupportRooms,
  markRoomRead,
  transferSupport,
  unreadSummary,
  type SupportSession
} from '@/api/chat'
import { permUsers } from '@/api/permission'
import ChatPanel from '@/components/ChatPanel.vue'

const loading = ref(false)
const rooms = ref<SupportSession[]>([])
const current = ref<SupportSession | null>(null)
/** roomId -> 未读数 */
const unreadMap = ref<Record<string, number>>({})
let timer: ReturnType<typeof setInterval> | null = null

/* 转接 */
const transferVisible = ref(false)
const transferTo = ref('')
const transferring = ref(false)
const admins = ref<Array<{ id: string; username: string; nickname?: string }>>([])

async function openTransfer() {
  try {
    const users = await permUsers()
    admins.value = users
      .filter((user) => user.role === 'ADMIN')
      .map((user) => ({ id: user.id, username: user.username, nickname: user.nickname }))
    transferTo.value = ''
    transferVisible.value = true
  } catch {
    // 拦截器已提示
  }
}

async function confirmTransfer() {
  if (!current.value || !transferTo.value) {
    return
  }
  transferring.value = true
  try {
    await transferSupport(current.value.roomId, transferTo.value)
    ElMessage.success('会话已转接')
    transferVisible.value = false
    await load()
    const latest = rooms.value.find((room) => room.roomId === current.value?.roomId)
    if (latest) {
      current.value = latest
    }
  } catch {
    // 拦截器已提示
  } finally {
    transferring.value = false
  }
}

async function loadUnread() {
  try {
    const summary = await unreadSummary()
    unreadMap.value = summary.rooms || {}
  } catch {
    // 忽略
  }
}

async function select(item: SupportSession) {
  current.value = item
  // 打开会话即视为已读
  try {
    await markRoomRead(item.roomId)
    unreadMap.value[item.roomId] = 0
  } catch {
    // 忽略
  }
}

const quickPhrases = ['您好，请问遇到什么问题？', '稍等，我帮您查一下', '已为您处理', '感谢您的反馈']

function timeText(value: string) {
  if (!value) {
    return ''
  }
  return value.replace('T', ' ').slice(5, 16)
}

async function load() {
  loading.value = true
  try {
    rooms.value = await listSupportRooms()
    if (current.value) {
      const latest = rooms.value.find((r) => r.roomId === current.value?.roomId)
      if (latest) {
        current.value = latest
      }
    }
  } catch {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  load()
  loadUnread()
  timer = setInterval(() => {
    load()
    loadUnread()
  }, 20000)
})

onUnmounted(() => {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
})
</script>

<style scoped>
.support {
  display: grid;
  grid-template-columns: 280px 1fr;
  gap: 16px;
  height: calc(100vh - 100px);
}
.sessions {
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 16px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.sessions-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 16px;
  border-bottom: 1px solid #eef0f3;
  font-weight: 700;
}
.session-list {
  flex: 1;
  overflow-y: auto;
}
.session {
  display: flex;
  gap: 8px;
  padding: 12px 14px;
  border-bottom: 1px solid #f4f6f8;
  cursor: pointer;
}
.session:hover {
  background: #f8fafc;
}
.session.active {
  background: #eef3ff;
}
.session-main {
  flex: 1;
  min-width: 0;
}
.session-name {
  font-size: 14px;
  font-weight: 600;
}
.session-badge {
  display: inline-block;
  min-width: 18px;
  height: 18px;
  margin-left: 6px;
  padding: 0 5px;
  border-radius: 9px;
  background: #ff4d4f;
  color: #fff;
  font-size: 11px;
  line-height: 18px;
  text-align: center;
}
.session-last {
  margin-top: 3px;
  color: #9aa0a6;
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.session-time {
  color: var(--text-muted);
  font-size: 12px;
  white-space: nowrap;
}
.placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 16px;
  color: #6b7280;
}
.placeholder-icon {
  font-size: 36px;
}
.chat-col {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
}
.chat-toolbar {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 10px 14px;
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 12px;
  font-size: 13px;
  color: #4b5563;
}
.chat-toolbar .rating {
  color: #ff8f1f;
}
.chat-toolbar .el-button {
  margin-left: auto;
}
.hint {
  color: #9aa0a6;
  font-size: 12px;
}
@media (max-width: 900px) {
  .support {
    grid-template-columns: 1fr;
    height: auto;
  }
}
</style>
