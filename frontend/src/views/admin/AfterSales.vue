<template>
  <div class="page">
    <el-card shadow="never">
      <template #header>
        <div class="header-row">
          <span class="title">售后仲裁</span>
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
        <el-table-column prop="merchantReply" label="商家回复" min-width="150" show-overflow-tooltip />
        <el-table-column prop="platformReply" label="平台意见" min-width="150" show-overflow-tooltip />
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 1">
              <el-button size="small" type="success" @click="openArbitrate(row, true)">支持退款</el-button>
              <el-button size="small" type="danger" plain @click="openArbitrate(row, false)">驳回</el-button>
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

    <el-dialog v-model="dialogVisible" :title="approve ? '支持退款' : '驳回售后'" width="520px">
      <el-alert
        v-if="approve"
        type="warning"
        :closable="false"
        title="确认后将执行全额退款，订单状态变为已取消"
        class="mb"
      />
      <el-form label-width="80px">
        <el-form-item label="仲裁意见">
          <el-input v-model="reply" type="textarea" :rows="3" maxlength="500" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button :type="approve ? 'success' : 'danger'" :loading="submitting" @click="submitArbitrate">
          {{ approve ? '确认退款' : '确认驳回' }}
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
  arbitrateAfterSale,
  listAdminAfterSales,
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

async function load() {
  loading.value = true
  try {
    const page = await listAdminAfterSales({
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

function openArbitrate(row: AfterSale, isApprove: boolean) {
  current.value = row
  approve.value = isApprove
  reply.value = ''
  dialogVisible.value = true
}

async function submitArbitrate() {
  if (!current.value) return
  submitting.value = true
  try {
    await arbitrateAfterSale(current.value.id, approve.value, reply.value.trim() || undefined)
    ElMessage.success(approve.value ? '已支持退款' : '已驳回售后')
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
.muted { color: #909399; }
.mb { margin-bottom: 14px; }
</style>
