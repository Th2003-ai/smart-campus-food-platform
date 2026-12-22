<template>
  <div class="page">
    <el-card shadow="never">
      <template #header>
        <div class="header-row">
          <span class="title">售后管理</span>
          <div class="toolbar">
            <el-select v-model="status" placeholder="全部状态" clearable style="width: 150px" @change="load">
              <el-option label="待商家处理" :value="0" />
              <el-option label="待平台仲裁" :value="1" />
              <el-option label="已退款" :value="2" />
              <el-option label="已驳回" :value="3" />
              <el-option label="已撤销" :value="4" />
            </el-select>
            <el-button @click="load">刷新</el-button>
          </div>
        </div>
      </template>

      <el-table v-loading="loading" :data="rows" border stripe>
        <el-table-column prop="afterSaleNo" label="售后单号" min-width="170" />
        <el-table-column prop="orderNo" label="订单号" min-width="170" />
        <el-table-column prop="reason" label="原因" min-width="130" />
        <el-table-column prop="description" label="问题说明" min-width="180" show-overflow-tooltip />
        <el-table-column label="申请金额" width="100">
          <template #default="{ row }">¥{{ Number(row.applyAmount || 0).toFixed(2) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)">{{ statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="凭证" width="100">
          <template #default="{ row }">
            <a v-for="url in parseEvidence(row.evidence)" :key="url" :href="url" target="_blank" rel="noopener" class="link">查看</a>
          </template>
        </el-table-column>
        <el-table-column prop="merchantReply" label="商家回复" min-width="160" show-overflow-tooltip />
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 0">
              <el-button size="small" type="success" @click="openHandle(row, true)">同意退款</el-button>
              <el-button size="small" type="danger" plain @click="openHandle(row, false)">拒绝</el-button>
            </template>
            <span v-else class="muted">-</span>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager">
        <el-pagination
          v-model:current-page="pageNum"
          v-model:page-size="pageSize"
          layout="total, prev, pager, next"
          :total="total"
          @current-change="load"
        />
      </div>
    </el-card>

    <el-dialog v-model="dialogVisible" :title="approve ? '同意退款' : '拒绝售后'" width="520px">
      <el-alert
        v-if="approve"
        type="warning"
        :closable="false"
        title="同意后将执行全额退款，订单状态变为已取消，无法恢复"
        class="mb"
      />
      <el-alert
        v-else
        type="info"
        :closable="false"
        title="拒绝后售后将进入平台仲裁，由管理员决定是否退款"
        class="mb"
      />
      <el-form label-width="80px">
        <el-form-item label="处理意见">
          <el-input v-model="reply" type="textarea" :rows="3" maxlength="500" show-word-limit placeholder="请填写处理说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button :type="approve ? 'success' : 'danger'" :loading="submitting" @click="submitHandle">
          {{ approve ? '确认同意并退款' : '确认拒绝' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'

import {
  AFTER_SALE_STATUS,
  approveMerchantAfterSale,
  listMerchantAfterSales,
  rejectMerchantAfterSale,
  type AfterSale
} from '@/api/afterSale'

const loading = ref(false)
const submitting = ref(false)
const rows = ref<AfterSale[]>([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(10)
const status = ref<number | undefined>(undefined)
const dialogVisible = ref(false)
const approve = ref(true)
const reply = ref('')
const current = ref<AfterSale | null>(null)

function statusText(v: number) { return AFTER_SALE_STATUS[v] || '未知' }
function statusType(v: number): 'warning' | 'danger' | 'success' | 'info' {
  if (v === 0) return 'warning'
  if (v === 1) return 'danger'
  if (v === 2) return 'success'
  return 'info'
}
function parseEvidence(value?: string): string[] {
  if (!value) return []
  try {
    const parsed = JSON.parse(value)
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string') : []
  } catch { return [] }
}

async function load() {
  loading.value = true
  try {
    const page = await listMerchantAfterSales({
      status: status.value,
      pageNum: pageNum.value,
      pageSize: pageSize.value
    })
    rows.value = page.list
    total.value = page.total
  } finally {
    loading.value = false
  }
}

function openHandle(row: AfterSale, isApprove: boolean) {
  current.value = row
  approve.value = isApprove
  reply.value = ''
  dialogVisible.value = true
}

async function submitHandle() {
  if (!current.value) return
  submitting.value = true
  try {
    if (approve.value) {
      await approveMerchantAfterSale(current.value.id, reply.value.trim() || undefined)
      ElMessage.success('已同意退款')
    } else {
      await rejectMerchantAfterSale(current.value.id, reply.value.trim() || undefined)
      ElMessage.success('已拒绝，转平台仲裁')
    }
    dialogVisible.value = false
    await load()
  } finally {
    submitting.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.header-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.title { font-weight: 600; font-size: 17px; }
.toolbar { display: flex; gap: 8px; }
.pager { margin-top: 14px; display: flex; justify-content: flex-end; }
.link { margin-right: 8px; color: var(--el-color-primary); }
.muted { color: #909399; }
.mb { margin-bottom: 14px; }
</style>
