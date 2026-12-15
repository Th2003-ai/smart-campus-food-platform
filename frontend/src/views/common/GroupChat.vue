<template>
  <div class="groups">
    <aside class="side">
      <div class="side-head">
        <span class="side-title">我的群聊</span>
        <el-button size="small" type="primary" @click="openCreate">建群</el-button>
      </div>
      <el-empty v-if="!groups.length" description="还没有群，点右上角建一个" :image-size="60" />
      <div
        v-for="g in groups"
        :key="g.roomId"
        class="group-item"
        :class="{ active: g.roomId === current }"
        @click="open(g)"
      >
        <div class="row">
          <span class="gname">{{ g.name }}</span>
          <span v-if="g.unread" class="badge">{{ g.unread > 99 ? '99+' : g.unread }}</span>
        </div>
        <div class="glast">{{ g.lastContent || '暂无消息' }}</div>
        <div class="gmeta">{{ g.memberCount || 1 }} 人 · {{ timeText(g.lastTime) }}</div>
      </div>
    </aside>

    <section class="pane">
      <ChatPanel
        v-if="current"
        :key="current"
        :room-id="current"
        :title="currentName"
        :subtitle="currentSub"
        placeholder="输入消息，Enter 发送"
      />
      <el-empty v-else description="选择左侧群聊开始聊天" />
    </section>

    <el-dialog v-model="createVisible" title="新建群聊" width="480px">
      <el-input v-model="formName" placeholder="群名称，例如：3 号楼拼单群" maxlength="32" show-word-limit />
      <el-input
        v-model="keyword"
        placeholder="搜索账号或昵称"
        clearable
        class="search"
        @input="loadCandidates"
      />
      <div class="cand-list">
        <label v-for="c in candidates" :key="c.userId" class="cand">
          <input v-model="picked" type="checkbox" :value="c.userId" />
          <span class="cand-name">{{ c.nickname || c.username }}</span>
          <span class="cand-role">{{ roleText(c.role) }}</span>
        </label>
        <div v-if="!candidates.length" class="empty-tip">没有可选用户</div>
      </div>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'

import ChatPanel from '@/components/ChatPanel.vue'
import {
  createGroup,
  groupCandidates,
  groupDetail,
  myGroups,
  type ChatGroup
} from '@/api/chat'

const groups = ref<ChatGroup[]>([])
const current = ref('')
const currentName = ref('')
const currentSub = ref('')

const createVisible = ref(false)
const creating = ref(false)
const formName = ref('')
const keyword = ref('')
const picked = ref<string[]>([])
const candidates = ref<Array<{ userId: string; username: string; nickname?: string; role: string }>>([])

const ROLE_TEXT: Record<string, string> = {
  STUDENT: '学生',
  MERCHANT: '商户',
  RIDER: '骑手',
  ADMIN: '客服'
}

function roleText(role: string) {
  return ROLE_TEXT[role] || role
}

function timeText(value?: string | null) {
  if (!value) {
    return ''
  }
  return value.replace('T', ' ').slice(5, 16)
}

async function load() {
  try {
    groups.value = await myGroups()
  } catch {
    ElMessage.warning('群列表加载失败')
  }
}

async function open(group: ChatGroup) {
  current.value = group.roomId
  currentName.value = group.name
  currentSub.value = `${group.memberCount || 1} 人`
  try {
    const detail = await groupDetail(group.roomId)
    currentSub.value = `${detail.members.length} 人 · 群主 ${
      detail.members.find((m) => m.userId === detail.ownerId)?.name || ''
    }`
  } catch {
    // 详情失败不影响聊天
  }
}

function openCreate() {
  createVisible.value = true
  formName.value = ''
  keyword.value = ''
  picked.value = []
  loadCandidates()
}

async function loadCandidates() {
  try {
    candidates.value = await groupCandidates(keyword.value || undefined)
  } catch {
    candidates.value = []
  }
}

async function submitCreate() {
  if (!formName.value.trim()) {
    ElMessage.warning('请填写群名称')
    return
  }
  creating.value = true
  try {
    const created = await createGroup(formName.value.trim(), picked.value)
    createVisible.value = false
    await load()
    await open({ roomId: created.roomId, name: created.name })
    ElMessage.success('群已创建')
  } catch (e: any) {
    ElMessage.error(e?.message || '建群失败')
  } finally {
    creating.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.groups {
  display: flex;
  gap: 16px;
  height: calc(100vh - 140px);
  min-height: 520px;
}
.side {
  width: 280px;
  flex-shrink: 0;
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 16px;
  padding: 14px;
  overflow-y: auto;
}
.side-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.side-title {
  font-weight: 700;
  font-size: 15px;
}
.group-item {
  padding: 10px 12px;
  border-radius: 12px;
  cursor: pointer;
  margin-bottom: 8px;
  border: 1px solid transparent;
}
.group-item:hover {
  background: #f7f8fa;
}
.group-item.active {
  background: #eef4ff;
  border-color: #cfe0ff;
}
.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.gname {
  font-weight: 600;
  font-size: 14px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.badge {
  background: #ff4d4f;
  color: #fff;
  border-radius: 10px;
  font-size: 11px;
  padding: 0 6px;
  line-height: 18px;
}
.glast {
  margin-top: 4px;
  color: #6b7280;
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.gmeta {
  margin-top: 2px;
  color: #9aa0a6;
  font-size: 11px;
}
.pane {
  flex: 1;
  min-width: 0;
}
.search {
  margin: 12px 0;
}
.cand-list {
  max-height: 260px;
  overflow-y: auto;
  border: 1px solid #eef0f3;
  border-radius: 10px;
  padding: 8px;
}
.cand {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 4px;
  font-size: 13px;
}
.cand-name {
  flex: 1;
}
.cand-role {
  color: #9aa0a6;
  font-size: 12px;
}
.empty-tip {
  color: #9aa0a6;
  font-size: 13px;
  text-align: center;
  padding: 12px 0;
}
</style>
