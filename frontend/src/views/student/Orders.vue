<template>
  <div class="page">
    <el-card shadow="never">
      <template #header>
        <div class="header">
          <span>我的订单</span>
          <el-radio-group v-model="status" size="small" @change="reload">
            <el-radio-button :value="undefined">全部</el-radio-button>
            <el-radio-button :value="0">待接单</el-radio-button>
            <el-radio-button :value="1">备餐中</el-radio-button>
            <el-radio-button :value="2">待取餐</el-radio-button>
            <el-radio-button :value="3">配送中</el-radio-button>
            <el-radio-button :value="4">已完成</el-radio-button>
            <el-radio-button :value="5">已取消</el-radio-button>
          </el-radio-group>
        </div>
      </template>

      <el-empty v-if="!loading && !orders.length" description="暂无订单" />

      <div v-else v-loading="loading" class="order-list">
        <div v-for="vo in orders" :key="vo.order.id" class="order-card">
          <div class="order-head">
            <div class="head-left">
              <span class="order-no">{{ vo.order.orderNo }}</span>
              <span class="text-muted">{{ vo.order.createTime }}</span>
            </div>
            <el-tag :type="orderStatusTagType(vo.order.orderStatus)" size="small">
              {{ vo.statusDesc || orderStatusText(vo.order.orderStatus) }}
            </el-tag>
          </div>

          <div class="order-items" @click="router.push(`/student/orders/${vo.order.id}`)">
            <div v-for="item in vo.items" :key="item.id" class="item-row">
              <div class="item-thumb">
                <el-image :src="dishCover({ dishId: item.dishId, dishImage: item.dishImage })" fit="cover" class="thumb-img">
                  <template #error><div class="thumb-placeholder">🍽</div></template>
                </el-image>
              </div>
              <span class="item-name">{{ item.dishName }}</span>
              <span class="text-muted">× {{ item.quantity }}</span>
              <span class="item-amount">¥{{ money(item.amount) }}</span>
            </div>
          </div>

          <div class="order-foot">
            <div class="foot-left text-muted">
              <span v-if="vo.order.pickupCode">取餐码 {{ vo.order.pickupCode }}</span>
              <span>{{ deliveryTypeText(vo.order.deliveryType) }}</span>
            </div>
            <div class="foot-right">
              <span class="total">合计 ¥{{ money(vo.order.totalAmount) }}</span>
              <el-button
                v-if="canCancelOrder(vo.order.orderStatus)"
                size="small"
                @click="onCancel(vo.order.id)"
              >
                取消订单
              </el-button>
              <el-button
                v-if="canReviewOrder(vo.order.orderStatus)"
                size="small"
                type="primary"
                @click="openReview(vo.order.id)"
              >
                评价
              </el-button>
              <el-button size="small" text @click="openChat(vo.order.id, 'MERCHANT')">
                联系商家
              </el-button>
              <el-button
                size="small"
                text
                :disabled="!vo.order.riderId"
                @click="openChat(vo.order.id, 'RIDER')"
              >
                联系骑手
              </el-button>
              <el-button size="small" text type="primary" @click="openChat(vo.order.id, 'GROUP')">
                订单群聊
              </el-button>
              <el-button size="small" text type="primary" @click="router.push(`/student/orders/${vo.order.id}`)">
                详情
              </el-button>
            </div>
          </div>
        </div>
      </div>

      <el-pagination
        v-if="page.total > page.pageSize"
        v-model:current-page="page.pageNum"
        :page-size="page.pageSize"
        :total="page.total"
        layout="prev, pager, next"
        class="pager"
        @current-change="load"
      />
    </el-card>

    <!-- 评价弹窗 -->
    <el-dialog v-model="reviewVisible" title="评价订单" width="480px">
      <el-form label-width="88px">
        <el-form-item label="口味评分" required>
          <el-rate v-model="reviewForm.tasteScore" :max="5" show-score />
        </el-form-item>
        <el-form-item label="服务评分">
          <el-rate v-model="reviewForm.serviceScore" :max="5" />
        </el-form-item>
        <el-form-item label="配送评分">
          <el-rate v-model="reviewForm.deliveryScore" :max="5" />
        </el-form-item>
        <el-form-item label="评价内容">
          <el-input
            v-model="reviewForm.content"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            placeholder="说说这次的用餐体验"
          />
        </el-form-item>
        <el-form-item label="上传图片">
          <el-upload
            v-model:file-list="reviewFiles"
            :auto-upload="false"
            list-type="picture-card"
            :limit="9"
            accept="image/*"
          >
            <div class="upload-trigger">＋</div>
          </el-upload>
          <div class="upload-tip">最多 9 张，提交时统一上传</div>
        </el-form-item>
        <el-form-item label="匿名">
          <el-switch v-model="reviewForm.anonymous" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="reviewVisible = false">取消</el-button>
        <el-button type="primary" :loading="reviewSubmitting" @click="onSubmitReview">提交评价</el-button>
      </template>
    </el-dialog>

    <!-- 订单聊天：联系商家 / 联系骑手（单聊）+ 可申请平台客服介入 -->
    <OrderChat
      v-model="chatVisible"
      :order-id="chatOrderId"
      :thread="chatThread"
      :title="chatTitle"
    />
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { UploadUserFile } from 'element-plus'

import { cancelOrder, listMyOrders, type OrderVO } from '@/api/order'
import { submitReview } from '@/api/review'
import { dmThread } from '@/api/chat'
import { smartUpload } from '@/api/file'
import {
  canCancelOrder,
  canReviewOrder,
  deliveryTypeText,
  money,
  orderStatusTagType,
  orderStatusText
} from '@/utils/dict'
import { dishCover } from '@/utils/image'
import OrderChat from '@/components/OrderChat.vue'

const router = useRouter()
const route = useRoute()

const chatVisible = ref(false)
const chatOrderId = ref('')
const chatThread = ref('')
const chatTitle = ref('订单沟通')

function openChat(orderId: string, peerRole: 'MERCHANT' | 'RIDER' | 'GROUP') {
  chatOrderId.value = orderId
  chatThread.value = dmThread(orderId, 'STUDENT', peerRole)
  chatTitle.value =
    peerRole === 'GROUP' ? '订单群聊' : peerRole === 'MERCHANT' ? '联系商家' : '联系骑手'
  chatVisible.value = true
}

const status = ref<number | undefined>(undefined)
const orders = ref<OrderVO[]>([])
const loading = ref(false)
const page = reactive({ pageNum: 1, pageSize: 10, total: 0 })

const reviewVisible = ref(false)
const reviewSubmitting = ref(false)
const reviewOrderId = ref('')
/** 待上传的图片（提交时才真正上传，避免选了又取消也占空间） */
const reviewFiles = ref<UploadUserFile[]>([])
const reviewForm = reactive({
  tasteScore: 5,
  serviceScore: 5,
  deliveryScore: 5,
  content: '',
  anonymous: false
})

async function load() {
  loading.value = true
  try {
    const res = await listMyOrders({
      status: status.value,
      pageNum: page.pageNum,
      pageSize: page.pageSize
    })
    orders.value = res.list
    page.total = res.total
  } catch {
    // 拦截器已统一提示
  } finally {
    loading.value = false
  }
}

function reload() {
  page.pageNum = 1
  load()
}

async function onCancel(orderId: string) {
  let reason = ''
  try {
    const res = await ElMessageBox.prompt('请填写取消原因（选填）', '取消订单', {
      inputPlaceholder: '如：不想要了',
      confirmButtonText: '确定取消',
      cancelButtonText: '再想想'
    })
    reason = (res.value || '').trim()
  } catch {
    return
  }
  try {
    await cancelOrder(orderId, reason || undefined)
    ElMessage.success('订单已取消')
    await load()
  } catch {
    // 已被商家接单等业务错误由拦截器提示
  }
}

function openReview(orderId: string) {
  reviewOrderId.value = orderId
  reviewForm.tasteScore = 5
  reviewForm.serviceScore = 5
  reviewForm.deliveryScore = 5
  reviewForm.content = ''
  reviewForm.anonymous = false
  reviewFiles.value = []
  reviewVisible.value = true
}

async function onSubmitReview() {
  if (!reviewForm.tasteScore) {
    ElMessage.warning('请先给口味打分')
    return
  }
  reviewSubmitting.value = true
  try {
    // 先把选中的图片上传到文件模块，拿到 URL 再随评价一起提交
    const images: string[] = []
    const rawFiles = reviewFiles.value
      .map((file) => file.raw)
      .filter((file): file is NonNullable<typeof file> => file != null)
    if (rawFiles.length > 0) {
      const results = await smartUpload(rawFiles)
      results
        .filter((item) => item.success && item.downloadUrl)
        .forEach((item) => images.push(item.downloadUrl as string))
      if (images.length < rawFiles.length) {
        ElMessage.warning('部分图片上传失败，已跳过')
      }
    }

    await submitReview({
      orderId: reviewOrderId.value,
      tasteScore: reviewForm.tasteScore,
      serviceScore: reviewForm.serviceScore || undefined,
      deliveryScore: reviewForm.deliveryScore || undefined,
      content: reviewForm.content.trim() || undefined,
      anonymous: reviewForm.anonymous,
      images: images.length > 0 ? images : undefined
    })
    ElMessage.success('评价成功，感谢反馈')
    reviewVisible.value = false
    await load()
  } catch {
    // 重复评价等业务错误由拦截器提示
  } finally {
    reviewSubmitting.value = false
  }
}

onMounted(async () => {
  await load()
  // 从订单详情点击“去评价”时，带上 review=orderId，直接打开该订单的评价弹窗
  const reviewId = typeof route.query.review === 'string' ? route.query.review : ''
  if (reviewId) {
    openReview(reviewId)
    // 清掉 query，避免刷新页面时重复弹出
    await router.replace({ path: '/student/orders' })
  }
})
</script>

<style scoped>
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}
.order-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-height: 60px;
}
.order-card {
  border: 1px solid #ebeef5;
  border-radius: 8px;
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.order-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.head-left {
  display: flex;
  gap: 12px;
  align-items: baseline;
  font-size: 13px;
}
.order-no {
  font-weight: 600;
}
.order-items {
  display: flex;
  flex-direction: column;
  gap: 8px;
  cursor: pointer;
}
.item-row {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 14px;
}
.item-thumb {
  width: 36px;
  height: 36px;
  border-radius: 4px;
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
.item-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.item-amount {
  width: 70px;
  text-align: right;
}
.order-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 10px;
  border-top: 1px dashed #ebeef5;
}
.foot-left {
  display: flex;
  gap: 14px;
  font-size: 12px;
}
.foot-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
.total {
  font-weight: 600;
  color: #f56c6c;
}
.text-muted {
  color: #909399;
}
.pager {
  margin-top: 16px;
  justify-content: center;
}
.upload-trigger {
  font-size: 24px;
  line-height: 1;
  color: #8c939d;
}
.upload-tip {
  width: 100%;
  font-size: 12px;
  color: #909399;
  line-height: 1.5;
}
</style>
