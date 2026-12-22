<template>
  <div class="page">
    <el-card shadow="never">
      <template #header>
        <div class="header-row">
          <div>
            <span class="title">售后服务</span>
            <span class="sub">已完成且已支付的订单可申请全额退款售后</span>
          </div>
          <el-button type="primary" @click="openApply">申请售后</el-button>
        </div>
      </template>

      <el-empty v-if="!loading && !rows.length" description="暂无售后申请" />
      <div v-else v-loading="loading" class="list">
        <el-card v-for="item in rows" :key="item.id" shadow="hover" class="item">
          <div class="item-head">
            <div>
              <b>{{ item.afterSaleNo }}</b>
              <span class="muted">订单 {{ item.orderNo || item.orderId }}</span>
            </div>
            <el-tag :type="statusType(item.status)">{{ statusText(item.status) }}</el-tag>
          </div>
          <div class="item-body">
            <div>原因：{{ item.reason }}</div>
            <div v-if="item.description">说明：{{ item.description }}</div>
            <div>申请金额：¥{{ Number(item.applyAmount || 0).toFixed(2) }}</div>
            <div v-if="item.approvedAmount != null">退款金额：¥{{ Number(item.approvedAmount).toFixed(2) }}</div>
            <div v-if="item.merchantReply">商家回复：{{ item.merchantReply }}</div>
            <div v-if="item.platformReply">平台处理：{{ item.platformReply }}</div>
            <div v-if="parseEvidence(item.evidence).length" class="evidences">
              凭证：
              <a v-for="url in parseEvidence(item.evidence)" :key="url" :href="url" target="_blank" rel="noopener">查看图片</a>
            </div>
          </div>
          <div class="item-foot">
            <span class="muted">{{ item.createTime }}</span>
            <el-button
              v-if="item.status === 0 || item.status === 1"
              size="small"
              type="danger"
              plain
              @click="cancel(item)"
            >撤销售后</el-button>
          </div>
        </el-card>
      </div>
    </el-card>

    <el-dialog v-model="dialogVisible" title="申请售后" width="560px">
      <el-form label-width="90px">
        <el-form-item label="申请订单">
          <el-select v-model="form.orderId" placeholder="选择已完成且已支付的订单" style="width: 100%">
            <el-option
              v-for="o in eligibleOrders"
              :key="o.id"
              :label="`${o.orderNo} · ¥${Number(o.totalAmount).toFixed(2)}`"
              :value="o.id"
            />
          </el-select>
          <div v-if="!eligibleOrders.length" class="tip">暂无可申请售后的已完成订单</div>
        </el-form-item>
        <el-form-item label="售后原因">
          <el-select v-model="form.reason" placeholder="请选择原因" style="width: 100%">
            <el-option v-for="r in reasons" :key="r" :label="r" :value="r" />
          </el-select>
        </el-form-item>
        <el-form-item label="问题说明">
          <el-input v-model="form.description" type="textarea" :rows="3" maxlength="500" show-word-limit />
        </el-form-item>
        <el-form-item label="凭证图片">
          <el-upload
            v-model:file-list="files"
            :auto-upload="false"
            list-type="picture-card"
            accept="image/*"
            :limit="6"
          >
            <div>+</div>
          </el-upload>
          <div class="tip">可选，最多 6 张；上传会自动使用文件模块（大图走分片续传）</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">提交申请</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { UploadUserFile } from 'element-plus'

import { listMyOrders, type Order } from '@/api/order'
import { smartUpload } from '@/api/file'
import {
  AFTER_SALE_STATUS,
  applyAfterSale,
  cancelAfterSale,
  listMyAfterSales,
  type AfterSale
} from '@/api/afterSale'

const loading = ref(false)
const submitting = ref(false)
const rows = ref<AfterSale[]>([])
const eligibleOrders = ref<Order[]>([])
const dialogVisible = ref(false)
const files = ref<UploadUserFile[]>([])
const reasons = ['餐品质量问题', '少送或错送', '配送超时', '包装破损', '其他']
const form = reactive({ orderId: '', reason: '', description: '' })

function statusText(status: number) {
  return AFTER_SALE_STATUS[status] || '未知状态'
}
function statusType(status: number): 'warning' | 'danger' | 'success' | 'info' {
  if (status === 0) return 'warning'
  if (status === 1) return 'danger'
  if (status === 2) return 'success'
  return 'info'
}
function parseEvidence(value?: string): string[] {
  if (!value) return []
  try {
    const parsed = JSON.parse(value)
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string') : []
  } catch {
    return []
  }
}

async function loadAfterSales() {
  loading.value = true
  try {
    rows.value = await listMyAfterSales()
  } finally {
    loading.value = false
  }
}

async function loadOrders() {
  try {
    const page = await listMyOrders({ pageNum: 1, pageSize: 100 })
    eligibleOrders.value = page.list
      .map((item) => item.order)
      .filter((o) => o.payStatus === 1 && o.orderStatus === 4)
  } catch {
    eligibleOrders.value = []
  }
}

async function openApply() {
  await loadOrders()
  form.orderId = ''
  form.reason = ''
  form.description = ''
  files.value = []
  dialogVisible.value = true
}

async function submit() {
  if (!form.orderId) {
    ElMessage.warning('请选择订单')
    return
  }
  if (!form.reason) {
    ElMessage.warning('请选择售后原因')
    return
  }
  submitting.value = true
  try {
    const evidence: string[] = []
    const rawFiles = files.value.map((f) => f.raw).filter((f): f is NonNullable<typeof f> => f != null)
    if (rawFiles.length) {
      const uploaded = await smartUpload(rawFiles)
      uploaded.filter((item) => item.success && item.downloadUrl).forEach((item) => evidence.push(item.downloadUrl as string))
      if (evidence.length < rawFiles.length) {
        ElMessage.warning('部分凭证上传失败，已跳过')
      }
    }
    await applyAfterSale({
      orderId: form.orderId,
      reason: form.reason,
      description: form.description.trim() || undefined,
      evidence: evidence.length ? evidence : undefined
    })
    ElMessage.success('售后申请已提交，等待商家处理')
    dialogVisible.value = false
    await Promise.all([loadAfterSales(), loadOrders()])
  } finally {
    submitting.value = false
  }
}

async function cancel(item: AfterSale) {
  await ElMessageBox.confirm(`确定撤销售后申请 ${item.afterSaleNo} 吗？`, '提示', { type: 'warning' })
  await cancelAfterSale(item.id)
  ElMessage.success('已撤销售后申请')
  await loadAfterSales()
}

onMounted(loadAfterSales)
</script>

<style scoped>
.header-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.title { font-weight: 600; font-size: 17px; }
.sub { margin-left: 12px; color: #909399; font-size: 13px; }
.list { display: grid; gap: 12px; }
.item-head, .item-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.item-body { margin: 12px 0; line-height: 1.9; color: #606266; }
.muted { color: #909399; font-size: 13px; margin-left: 8px; }
.item-foot { border-top: 1px solid #f0f2f5; padding-top: 10px; }
.evidences a { margin-right: 12px; color: var(--el-color-primary); }
.tip { color: #909399; font-size: 12px; margin-top: 6px; }
</style>
