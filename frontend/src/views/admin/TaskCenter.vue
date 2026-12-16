<template>
  <div class="page" v-loading="loading">
    <el-card shadow="never">
      <template #header>
        <div class="header">
          <div>
            <span class="title">定时任务</span>
            <span class="sub">执行记录、开关与手动触发（多实例下同一任务只会跑一次）</span>
          </div>
          <div class="header-right">
            <el-button size="small" :loading="loading" @click="load">刷新</el-button>
          </div>
        </div>
      </template>

      <el-empty v-if="!loading && !tasks.length" description="暂无已注册的定时任务" />

      <el-table v-else :data="tasks" stripe>
        <el-table-column label="任务" min-width="240">
          <template #default="{ row }">
            <div class="task-title">{{ row.title }}</div>
            <div class="task-name">{{ row.name }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="schedule" label="调度" width="120" />
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-switch
              :model-value="row.enabled"
              :loading="toggling === row.name"
              @change="(v: boolean | string | number) => onToggle(row, Boolean(v))"
            />
          </template>
        </el-table-column>
        <el-table-column label="上次执行" min-width="220">
          <template #default="{ row }">
            <template v-if="row.lastRun">
              <el-tag :type="statusType(row.lastRun.status)" size="small">
                {{ statusText(row.lastRun.status) }}
              </el-tag>
              <span class="meta">
                {{ row.lastRun.triggerType === 'MANUAL' ? '手动' : '定时' }} ·
                {{ row.lastRun.durationMs }}ms ·
                扫 {{ row.lastRun.scanned }} / 处理 {{ row.lastRun.affected }}
              </span>
              <div class="meta">{{ formatTime(row.lastRun.createTime) }}</div>
              <div v-if="row.lastRun.error" class="error-text">{{ row.lastRun.error }}</div>
              <div v-else-if="row.lastRun.message" class="meta">{{ row.lastRun.message }}</div>
            </template>
            <span v-else class="meta">尚未执行过</span>
          </template>
        </el-table-column>
        <el-table-column label="说明" min-width="260">
          <template #default="{ row }">
            <span class="desc">{{ row.description }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" align="center" fixed="right">
          <template #default="{ row }">
            <el-button text type="primary" size="small" :loading="running === row.name" @click="onRun(row)">
              立即执行
            </el-button>
            <el-button text size="small" @click="openLogs(row)">记录</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-drawer v-model="logsVisible" :title="`执行记录 · ${currentTask?.title ?? ''}`" size="720px">
      <div class="drawer-toolbar">
        <el-button size="small" :loading="logsLoading" @click="loadLogs">刷新</el-button>
        <span class="meta">最近 50 条</span>
      </div>
      <el-table :data="logs" size="small" stripe v-loading="logsLoading" empty-text="暂无执行记录">
        <el-table-column prop="createTime" label="时间" width="170" />
        <el-table-column label="结果" width="90">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)" size="small">{{ statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="triggerType" label="触发" width="80" />
        <el-table-column prop="scanned" label="扫描" width="70" />
        <el-table-column prop="affected" label="处理" width="70" />
        <el-table-column prop="durationMs" label="耗时(ms)" width="90" />
        <el-table-column label="说明 / 错误" min-width="220">
          <template #default="{ row }">
            <div v-if="row.error" class="error-text">{{ row.error }}</div>
            <span v-else>{{ row.message || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="node" label="节点" width="120" show-overflow-tooltip />
      </el-table>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'

import { listTaskLogs, listTasks, runTask, setTaskEnabled, type TaskItem, type TaskLog } from '@/api/task'

const loading = ref(false)
const tasks = ref<TaskItem[]>([])
const running = ref('')
const toggling = ref('')

const logsVisible = ref(false)
const logsLoading = ref(false)
const logs = ref<TaskLog[]>([])
const currentTask = ref<TaskItem | null>(null)

async function load() {
  loading.value = true
  try {
    tasks.value = await listTasks()
  } catch {
    // 拦截器统一提示
  } finally {
    loading.value = false
  }
}

async function onRun(row: TaskItem) {
  running.value = row.name
  try {
    const result = await runTask(row.name)
    ElMessage.success(
      result.message
        ? `执行完成：${result.message}`
        : `执行完成：扫描 ${result.scanned}，处理 ${result.affected}`
    )
    await load()
    if (logsVisible.value && currentTask.value?.name === row.name) {
      await loadLogs()
    }
  } catch {
    // 拦截器统一提示
  } finally {
    running.value = ''
  }
}

async function onToggle(row: TaskItem, enabled: boolean) {
  toggling.value = row.name
  try {
    await setTaskEnabled(row.name, enabled)
    row.enabled = enabled
    ElMessage.success(enabled ? '任务已开启（30 秒内生效）' : '任务已关闭')
  } catch {
    // 拦截器统一提示
  } finally {
    toggling.value = ''
  }
}

async function openLogs(row: TaskItem) {
  currentTask.value = row
  logsVisible.value = true
  await loadLogs()
}

async function loadLogs() {
  if (!currentTask.value) return
  logsLoading.value = true
  try {
    logs.value = await listTaskLogs(currentTask.value.name, 50)
  } catch {
    // 拦截器统一提示
  } finally {
    logsLoading.value = false
  }
}

function statusText(status: string) {
  if (status === 'SUCCESS') return '成功'
  if (status === 'FAILED') return '失败'
  return status
}

function statusType(status: string) {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILED') return 'danger'
  return 'info'
}

function formatTime(value?: string | null) {
  if (!value) return '-'
  return value.replace('T', ' ').slice(0, 19)
}

onMounted(load)
</script>

<style scoped>
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.title {
  font-weight: 600;
  margin-right: 8px;
}
.sub,
.meta {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.task-title {
  font-weight: 500;
}
.task-name {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  font-family: monospace;
}
.desc {
  color: var(--el-text-color-regular);
  font-size: 12px;
}
.error-text {
  color: var(--el-color-danger);
  font-size: 12px;
  word-break: break-all;
}
.drawer-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}
</style>