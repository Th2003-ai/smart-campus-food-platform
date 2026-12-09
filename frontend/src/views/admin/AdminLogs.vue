<template>
  <div class="page">
    <el-card shadow="never" class="filter-card">
      <el-form :inline="true" :model="filters" class="filter-form" @submit.prevent="search">
        <el-form-item label="操作人ID">
          <el-input v-model="filters.userId" clearable placeholder="如 U1001" style="width: 150px" />
        </el-form-item>
        <el-form-item label="模块">
          <el-select v-model="filters.module" clearable placeholder="全部" style="width: 140px">
            <el-option v-for="item in modules" :key="item" :label="item" :value="item" />
          </el-select>
        </el-form-item>
        <el-form-item label="关键字">
          <el-input
            v-model="filters.keyword"
            clearable
            placeholder="操作描述 / 对象ID / 明细"
            style="width: 210px"
            @keyup.enter="search"
          />
        </el-form-item>
        <el-form-item label="时间范围">
          <el-date-picker
            v-model="filters.range"
            type="datetimerange"
            value-format="YYYY-MM-DD HH:mm:ss"
            start-placeholder="开始时间"
            end-placeholder="结束时间"
            style="width: 350px"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="search">查询</el-button>
          <el-button @click="reset">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card shadow="never">
      <template #header>
        <div class="header">
          <div>
            <span>操作日志</span>
            <span class="total">共 {{ total }} 条</span>
          </div>
          <div class="header-right">
            <span class="hint">写接口自动记录，不包含查询请求</span>
            <el-button size="small" :loading="loading" @click="load">刷新</el-button>
            <el-button size="small" type="danger" plain @click="onClean">清理 30 天前</el-button>
          </div>
        </div>
      </template>

      <el-table v-loading="loading" :data="list" stripe empty-text="暂无操作日志">
        <el-table-column prop="createTime" label="操作时间" width="170" />
        <el-table-column label="操作人" min-width="150">
          <template #default="{ row }">
            <div class="operator">
              <span>{{ row.username || '-' }}</span>
              <span v-if="row.userId" class="sub">{{ row.userId }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="role" label="角色" width="100" />
        <el-table-column prop="module" label="模块" width="120" />
        <el-table-column prop="action" label="操作" min-width="190" show-overflow-tooltip />
        <el-table-column prop="targetId" label="对象ID" width="130" show-overflow-tooltip />
        <el-table-column prop="ip" label="来源IP" width="130" show-overflow-tooltip />
        <el-table-column label="耗时" width="95" align="right">
          <template #default="{ row }">{{ row.costMs == null ? '-' : `${row.costMs} ms` }}</template>
        </el-table-column>
        <el-table-column label="结果" width="85" align="center">
          <template #default="{ row }">
            <el-tag :type="row.success ? 'success' : 'danger'" size="small" effect="light">
              {{ row.success ? '成功' : '失败' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80" align="center" fixed="right">
          <template #default="{ row }">
            <el-button text type="primary" size="small" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="pager">
        <el-pagination
          v-model:current-page="pageNum"
          v-model:page-size="pageSize"
          background
          layout="total, sizes, prev, pager, next"
          :total="total"
          :page-sizes="[10, 20, 50, 100]"
          @current-change="load"
          @size-change="onSizeChange"
        />
      </div>
    </el-card>

    <el-drawer v-model="detailVisible" title="操作日志详情" size="560px">
      <template v-if="current">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="操作时间">{{ current.createTime || '-' }}</el-descriptions-item>
          <el-descriptions-item label="操作人">
            {{ current.username || '-' }}
            <span v-if="current.userId" class="sub">{{ current.userId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="角色">{{ current.role || '-' }}</el-descriptions-item>
          <el-descriptions-item label="模块">{{ current.module || '-' }}</el-descriptions-item>
          <el-descriptions-item label="操作">{{ current.action || '-' }}</el-descriptions-item>
          <el-descriptions-item label="对象ID">{{ current.targetId || '-' }}</el-descriptions-item>
          <el-descriptions-item label="请求地址">{{ current.uri || '-' }}</el-descriptions-item>
          <el-descriptions-item label="来源IP">{{ current.ip || '-' }}</el-descriptions-item>
          <el-descriptions-item label="耗时">
            {{ current.costMs == null ? '-' : `${current.costMs} ms` }}
          </el-descriptions-item>
          <el-descriptions-item label="结果">
            <el-tag :type="current.success ? 'success' : 'danger'" size="small">
              {{ current.success ? '成功' : '失败' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item v-if="!current.success" label="失败原因">
            {{ current.errorMessage || '-' }}
          </el-descriptions-item>
        </el-descriptions>

        <div class="detail-title">明细 JSON</div>
        <pre class="json">{{ prettyDetail }}</pre>
      </template>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import { cleanLogs, logDetail, logModules, pageLogs, type OperationLogItem } from '@/api/log'

const loading = ref(false)
const list = ref<OperationLogItem[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(20)
const modules = ref<string[]>([])

const filters = reactive({
  userId: '',
  module: '',
  keyword: '',
  range: [] as string[]
})

const detailVisible = ref(false)
const current = ref<OperationLogItem | null>(null)

const prettyDetail = computed(() => {
  const raw = current.value?.detail
  if (!raw) return '无'
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
})

async function load() {
  loading.value = true
  try {
    const result = await pageLogs({
      pageNum: pageNum.value,
      pageSize: pageSize.value,
      userId: filters.userId.trim() || undefined,
      module: filters.module || undefined,
      keyword: filters.keyword.trim() || undefined,
      startTime: filters.range?.[0],
      endTime: filters.range?.[1]
    })
    list.value = result.list
    total.value = result.total
  } catch {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

function search() {
  pageNum.value = 1
  load()
}

function reset() {
  filters.userId = ''
  filters.module = ''
  filters.keyword = ''
  filters.range = []
  pageNum.value = 1
  load()
}

function onSizeChange() {
  pageNum.value = 1
  load()
}

async function openDetail(row: OperationLogItem) {
  current.value = row
  detailVisible.value = true
  try {
    current.value = await logDetail(row.id)
  } catch {
    // 列表里已有明细，详情接口失败时保留列表数据
  }
}

async function onClean() {
  try {
    await ElMessageBox.confirm('将删除 30 天之前的操作日志，且不可恢复，是否继续？', '清理日志', {
      type: 'warning'
    })
    const count = await cleanLogs(30)
    ElMessage.success(`已清理 ${count} 条日志`)
    pageNum.value = 1
    await load()
  } catch {
    // 取消或接口错误
  }
}

onMounted(async () => {
  load()
  try {
    modules.value = await logModules()
  } catch {
    // 下拉列表加载失败不影响主列表
  }
})
</script>

<style scoped>
.filter-card {
  margin-bottom: 14px;
}
.filter-form :deep(.el-form-item) {
  margin-bottom: 0;
}
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.header-right {
  display: flex;
  align-items: center;
  gap: 10px;
}
.total {
  margin-left: 8px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.operator {
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}
.sub {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  margin-left: 8px;
}
.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
.detail-title {
  margin: 18px 0 8px;
  font-weight: 600;
}
.json {
  margin: 0;
  padding: 12px;
  max-height: 420px;
  overflow: auto;
  background: var(--el-fill-color-light);
  border-radius: 6px;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
}
</style>
