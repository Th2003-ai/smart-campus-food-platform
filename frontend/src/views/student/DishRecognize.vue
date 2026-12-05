<template>
  <div class="page">
    <el-card shadow="never" class="intro">
      <template #header>
        <div class="intro-head">
          <span class="title">拍照识菜</span>
          <el-tag type="info" size="small" effect="plain">ChineseFoodNet · 208 类</el-tag>
        </div>
      </template>
      <p class="text-muted">
        上传一张<b>只拍一道菜</b>的照片，系统会识别它是哪道菜，并给出最可能的几道候选。
        识别准确率约 <b>80%</b>（官方测试集 top-1），请在光线充足、菜品完整入镜时拍摄。
      </p>
    </el-card>

    <el-row :gutter="16" class="body">
      <!-- 左：上传与预览 -->
      <el-col :xs="24" :md="11">
        <el-card shadow="never">
          <template #header>1 · 选择照片</template>

          <el-upload
            v-if="!previewUrl"
            drag
            :auto-upload="false"
            :show-file-list="false"
            accept="image/jpeg,image/png,image/webp,image/bmp"
            :on-change="onFileChange"
            class="uploader"
          >
            <el-icon class="uploader-icon"><UploadFilled /></el-icon>
            <div class="uploader-text">
              把图片拖到这里，或<em>点击选择</em>
            </div>
            <template #tip>
              <div class="text-muted small">支持 JPG / PNG / WebP / BMP，单张不超过 10MB</div>
            </template>
          </el-upload>

          <div v-else class="preview-wrap">
            <img :src="previewUrl" class="preview" alt="待识别图片" />
            <div class="preview-meta text-muted small">
              {{ fileName }}<span v-if="fileSizeMb"> · {{ fileSizeMb }} MB</span>
            </div>
          </div>

          <div class="actions">
            <el-button
              type="primary"
              :loading="loading"
              :disabled="!file"
              @click="onRecognize"
            >
              {{ loading ? '识别中…' : '开始识别' }}
            </el-button>
            <el-button v-if="previewUrl" :disabled="loading" @click="reset">换一张</el-button>
          </div>

          <el-alert
            v-if="errorMsg"
            :title="errorMsg"
            type="error"
            :closable="false"
            show-icon
            class="mt12"
          />
        </el-card>

        <el-card shadow="never" class="mt16">
          <template #header>拍摄建议</template>
          <ul class="tips">
            <li><b>只拍一道菜</b>：多菜同框（整盘套餐、火锅）会识别错误</li>
            <li><b>菜品占画面主体</b>：避免餐具、手、背景占太大比例</li>
            <li><b>光线充足、避免反光</b>：暗光与强反光会明显降低准确率</li>
            <li><b>别过度裁切</b>：菜品被切掉一半时容易认错</li>
          </ul>
        </el-card>
      </el-col>

      <!-- 右：识别结果 -->
      <el-col :xs="24" :md="13">
        <el-card shadow="never" class="result-card">
          <template #header>2 · 识别结果</template>

          <el-empty v-if="!result" description="选择照片并点击「开始识别」" />

          <div v-else>
            <el-alert
              v-if="result.lowConfidence"
              title="这张图不太确定"
              :description="result.tip"
              type="warning"
              :closable="false"
              show-icon
              class="mb16"
            />

            <div class="best">
              <el-progress
                type="circle"
                :percentage="percent(result.best.probability)"
                :width="96"
                :stroke-width="8"
                :color="colorOf(result.best.probability)"
              />
              <div class="best-info">
                <div class="best-label text-muted small">最可能是</div>
                <div class="best-name">{{ result.best.name }}</div>
                <div class="text-muted small">
                  置信度 {{ percent(result.best.probability) }}% · 类别编号 {{ result.best.code }}
                </div>
              </div>
            </div>

            <!-- 联动：能不能在食堂点到这道菜 -->
            <div v-if="result.linkage" class="linkage">
              <el-alert
                :title="result.linkage.message"
                :type="result.linkage.orderable ? 'success' : 'warning'"
                :closable="false"
                show-icon
              />

              <div v-if="result.linkage.dishes.length" class="dish-list">
                <div v-for="d in result.linkage.dishes" :key="d.dishId" class="dish-item">
                  <div class="dish-main">
                    <div class="dish-name">{{ d.dishName }}</div>
                    <div class="text-muted small">
                      ¥{{ Number(d.price).toFixed(2) }}
                      <span v-if="d.monthlySales"> · 月售 {{ d.monthlySales }}</span>
                      <span v-if="!d.orderable" class="off-shelf"> · 已下架或售罄</span>
                    </div>
                  </div>
                  <el-button
                    type="primary"
                    size="small"
                    :disabled="!d.orderable"
                    @click="goDish(d.dishId)"
                  >
                    去下单
                  </el-button>
                </div>
              </div>

              <div v-if="result.linkage.alternatives.length" class="alt">
                <div class="text-muted small mb8">食堂在售的相近菜品</div>
                <div class="alt-wrap">
                  <el-button
                    v-for="d in result.linkage.alternatives"
                    :key="d.dishId"
                    size="small"
                    plain
                    @click="goDish(d.dishId)"
                  >
                    {{ d.dishName }} ¥{{ Number(d.price).toFixed(2) }}
                  </el-button>
                </div>
              </div>

              <div v-if="result.linkage.recognizableDishCount" class="text-muted small mt8">
                本店共 {{ result.linkage.recognizableDishCount }} 道菜支持拍照识别
              </div>
            </div>

            <el-divider content-position="left">候选菜名</el-divider>

            <div v-for="(item, idx) in result.candidates" :key="item.code" class="cand">
              <div class="cand-head">
                <span class="cand-rank">{{ idx + 1 }}</span>
                <span class="cand-name" :class="{ first: idx === 0 }">{{ item.name }}</span>
                <span class="cand-prob text-muted">{{ percent(item.probability) }}%</span>
              </div>
              <el-progress
                :percentage="percent(item.probability)"
                :show-text="false"
                :stroke-width="6"
                :color="colorOf(item.probability)"
              />
            </div>

            <div class="meta text-muted small">
              <span>耗时 {{ result.elapsedMs }} ms</span>
              <span>原图 {{ result.imageWidth }}×{{ result.imageHeight }}</span>
              <span>{{ result.tta ? '水平翻转 TTA' : '单视角' }}</span>
              <span>{{ result.modelVersion }}</span>
            </div>
          </div>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup lang="ts">
import { onUnmounted, ref } from 'vue'
import { ElMessage, type UploadFile } from 'element-plus'
import { useRouter } from 'vue-router'

import { recognizeDish, type DishRecognitionResult } from '@/api/dishVision'

const router = useRouter()
const MAX_MB = 10

const file = ref<File | null>(null)
const previewUrl = ref('')
const fileName = ref('')
const fileSizeMb = ref(0)
const loading = ref(false)
const result = ref<DishRecognitionResult | null>(null)
const errorMsg = ref('')

onUnmounted(() => {
  if (previewUrl.value) {
    URL.revokeObjectURL(previewUrl.value)
  }
})

function onFileChange(uploadFile: UploadFile) {
  const raw = uploadFile.raw
  if (!raw) {
    return
  }
  if (!raw.type.startsWith('image/')) {
    ElMessage.error('请选择图片文件')
    return
  }
  if (raw.size > MAX_MB * 1024 * 1024) {
    ElMessage.error(`图片不能超过 ${MAX_MB}MB`)
    return
  }
  if (previewUrl.value) {
    URL.revokeObjectURL(previewUrl.value)
  }
  file.value = raw
  fileName.value = raw.name
  fileSizeMb.value = Math.round((raw.size / 1024 / 1024) * 10) / 10
  previewUrl.value = URL.createObjectURL(raw)
  result.value = null
  errorMsg.value = ''
}

async function onRecognize() {
  if (!file.value) {
    return
  }
  loading.value = true
  errorMsg.value = ''
  try {
    result.value = await recognizeDish(file.value, 5)
  } catch (e) {
    // 业务错误已由 request 拦截器提示，这里只保留就地提示
    errorMsg.value = e instanceof Error ? e.message : '识别失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

function reset() {
  if (previewUrl.value) {
    URL.revokeObjectURL(previewUrl.value)
  }
  file.value = null
  previewUrl.value = ''
  fileName.value = ''
  fileSizeMb.value = 0
  result.value = null
  errorMsg.value = ''
}

function percent(p: number) {
  return Math.round(Math.max(0, Math.min(1, p)) * 100)
}

/** 跳到菜品详情页完成下单 */
function goDish(dishId: string) {
  router.push(`/student/dish/${dishId}`)
}

function colorOf(p: number) {
  if (p >= 0.6) {
    return '#67c23a'
  }
  if (p >= 0.35) {
    return '#e6a23c'
  }
  return '#f56c6c'
}
</script>

<style scoped>
.intro-head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.title {
  font-size: 16px;
  font-weight: 600;
}
.body {
  margin-top: 16px;
}
.uploader-icon {
  font-size: 44px;
  color: var(--el-text-color-placeholder);
  margin-bottom: 8px;
}
.uploader-text {
  color: var(--el-text-color-regular);
}
.uploader-text em {
  color: var(--campus-primary, #409eff);
  font-style: normal;
}
.uploader :deep(.el-upload-dragger) {
  padding: 28px 16px;
}
.preview-wrap {
  text-align: center;
}
.preview {
  max-width: 100%;
  max-height: 320px;
  border-radius: 8px;
  object-fit: contain;
}
.preview-meta {
  margin-top: 8px;
  word-break: break-all;
}
.actions {
  margin-top: 16px;
  display: flex;
  gap: 8px;
}
.tips {
  margin: 0;
  padding-left: 18px;
  line-height: 1.9;
  color: var(--el-text-color-regular);
}
.best {
  display: flex;
  align-items: center;
  gap: 20px;
}
.best-name {
  font-size: 26px;
  font-weight: 700;
  margin: 4px 0;
}
.cand {
  margin-bottom: 10px;
}
.cand-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}
.cand-rank {
  width: 18px;
  height: 18px;
  line-height: 18px;
  text-align: center;
  border-radius: 50%;
  background: var(--el-fill-color);
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.cand-name.first {
  font-weight: 600;
}
.cand-prob {
  margin-left: auto;
}
.meta {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 16px;
  padding-top: 12px;
  border-top: 1px dashed var(--el-border-color-lighter);
}
.linkage {
  margin-top: 16px;
}
.dish-list {
  margin-top: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.dish-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
}
.dish-main {
  flex: 1;
  min-width: 0;
}
.dish-name {
  font-weight: 600;
  margin-bottom: 2px;
}
.off-shelf {
  color: var(--el-color-danger);
}
.alt {
  margin-top: 12px;
}
.alt-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.alt-wrap :deep(.el-button) {
  margin-left: 0;
}
.mt8 {
  margin-top: 8px;
}
.mb8 {
  margin-bottom: 8px;
}
.mt12 {
  margin-top: 12px;
}
.mt16 {
  margin-top: 16px;
}
.mb16 {
  margin-bottom: 16px;
}
.small {
  font-size: 12px;
}
</style>
