<template>
  <div class="page" v-loading="loading">
    <el-card shadow="never" class="mb">
      <template #header>
        <div class="header">
          <div>
            <span class="title">AI 模型配置</span>
            <span class="sub">保存后最多 60 秒生效，无需重启；Key 只保存不回显</span>
          </div>
          <div class="header-right">
            <el-tag :type="health?.available ? 'success' : 'info'" size="small">
              {{ health?.available ? '可用' : '未启用/未配置' }}
            </el-tag>
            <el-tag v-if="health?.circuit?.open" type="danger" size="small">熔断中</el-tag>
            <el-button size="small" :loading="testing" @click="onTest">测试连接</el-button>
            <el-button size="small" :loading="loading" @click="loadAll">刷新</el-button>
          </div>
        </div>
      </template>

      <el-form :model="form" label-width="120px" class="form">
        <el-form-item label="配置来源">
          <el-tag size="small" type="info">{{ config?.source || '-' }}</el-tag>
          <span class="hint">
            数据库优先（ai_config 表默认行），表里没有配置时回落到 application.yml
          </span>
        </el-form-item>
        <el-form-item label="服务商">
          <el-input v-model="form.provider" placeholder="openai-compatible / dashscope / deepseek" />
        </el-form-item>
        <el-form-item label="API 地址">
          <el-input v-model="form.apiUrl" placeholder="https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions" />
        </el-form-item>
        <el-form-item label="模型名称">
          <el-input v-model="form.model" placeholder="qwen-plus / qwen3-max / deepseek-chat" />
        </el-form-item>
        <el-form-item label="API Key">
          <el-input
            v-model="form.apiKey"
            type="password"
            show-password
            :placeholder="config?.apiKeyConfigured ? `已配置（${config.apiKeyMasked}），留空表示不修改` : '尚未配置，请粘贴 Key'"
          />
        </el-form-item>
        <el-form-item label="温度">
          <el-input-number v-model="form.temperature" :min="0" :max="2" :step="0.1" :precision="2" />
          <span class="hint">客服/点餐建议 0.3 ~ 0.7</span>
        </el-form-item>
        <el-form-item label="最大输出 Token">
          <el-input-number v-model="form.maxTokens" :min="128" :max="8192" :step="128" />
        </el-form-item>
        <el-form-item label="读超时(ms)">
          <el-input-number v-model="form.timeoutMs" :min="1000" :max="180000" :step="1000" />
          <span class="hint">非流式整段生成；流式按「两次增量间隔」单独控制</span>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
          <span class="hint">关闭后所有 AI 接口走降级逻辑（关键词检索 / 知识库 / 建工单）</span>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" @click="onSave">保存配置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-tabs v-model="tab" @tab-change="onTabChange">
      <el-tab-pane label="调用统计" name="metrics">
        <el-card shadow="never">
          <div class="stats">
            <div class="stat"><span class="stat-value">{{ health?.metrics?.totalCalls ?? 0 }}</span><span class="stat-label">累计调用</span></div>
            <div class="stat"><span class="stat-value">{{ health?.metrics?.failures ?? 0 }}</span><span class="stat-label">失败次数</span></div>
            <div class="stat"><span class="stat-value">{{ health?.metrics?.failureRate ?? 0 }}%</span><span class="stat-label">失败率</span></div>
            <div class="stat"><span class="stat-value">{{ health?.circuit?.consecutiveFailures ?? 0 }}</span><span class="stat-label">连续失败</span></div>
          </div>
          <el-table :data="health?.metrics?.capabilities ?? []" size="small" stripe empty-text="还没有调用记录">
            <el-table-column prop="capability" label="能力" min-width="160" />
            <el-table-column prop="calls" label="调用次数" width="100" />
            <el-table-column prop="failures" label="失败" width="80" />
            <el-table-column prop="avgLatencyMs" label="平均耗时(ms)" width="130" />
            <el-table-column prop="promptTokens" label="输入 Token" width="120" />
            <el-table-column prop="completionTokens" label="输出 Token" width="120" />
            <el-table-column prop="lastError" label="最近错误" min-width="220" show-overflow-tooltip />
          </el-table>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="最近调用" name="calls">
        <el-card shadow="never">
          <el-table :data="calls" size="small" stripe empty-text="暂无调用记录（需先执行 ai_call_log 升级脚本）">
            <el-table-column prop="createTime" label="时间" width="170" />
            <el-table-column prop="capability" label="能力" width="140" />
            <el-table-column prop="model" label="模型" min-width="140" show-overflow-tooltip />
            <el-table-column label="结果" width="80">
              <template #default="{ row }">
                <el-tag :type="row.success ? 'success' : 'danger'" size="small">{{ row.success ? '成功' : '失败' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="latencyMs" label="耗时(ms)" width="100" />
            <el-table-column prop="totalTokens" label="Token" width="90" />
            <el-table-column prop="errorMsg" label="错误" min-width="200" show-overflow-tooltip />
          </el-table>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="提示词模板" name="prompts">
        <el-card shadow="never">
          <div class="drawer-toolbar">
            <el-button size="small" :loading="promptLoading" @click="onReloadPrompts">重载提示词</el-button>
            <span class="hint">
              模板来自 prompts/*.md；配置 campus.ai.prompt-path 后可用外部目录覆盖，改完点重载即可生效
            </span>
          </div>
          <el-table :data="prompts" size="small" stripe>
            <el-table-column prop="name" label="模板名" min-width="180" />
            <el-table-column prop="chars" label="字符数" width="100" />
            <el-table-column prop="version" label="版本" width="120" />
            <el-table-column label="来源" width="140">
              <template #default="{ row }">
                <el-tag size="small" :type="row.externalOverride ? 'warning' : 'info'">
                  {{ row.externalOverride ? '外部目录覆盖' : 'classpath' }}
                </el-tag>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'

import {
  getAiConfig,
  getAiHealth,
  listAiCalls,
  listPrompts,
  reloadPrompts,
  saveAiConfig,
  testAiConnection,
  type AiCallRow,
  type AiConfigView,
  type AiHealth,
  type PromptItem
} from '@/api/aiAdmin'

const loading = ref(false)
const saving = ref(false)
const testing = ref(false)
const promptLoading = ref(false)
const tab = ref('metrics')

const config = ref<AiConfigView | null>(null)
const health = ref<AiHealth | null>(null)
const calls = ref<AiCallRow[]>([])
const prompts = ref<PromptItem[]>([])

const form = reactive({
  provider: '',
  apiUrl: '',
  model: '',
  apiKey: '',
  temperature: 0.7,
  maxTokens: 2048,
  timeoutMs: 45000,
  enabled: true
})

async function loadAll() {
  loading.value = true
  try {
    const [cfg, h, p] = await Promise.all([getAiConfig(), getAiHealth(), listPrompts()])
    config.value = cfg
    health.value = h
    prompts.value = p
    Object.assign(form, {
      provider: cfg.provider ?? '',
      apiUrl: cfg.apiUrl ?? '',
      model: cfg.model ?? '',
      apiKey: '',
      temperature: cfg.temperature ?? 0.7,
      maxTokens: cfg.maxTokens ?? 2048,
      timeoutMs: cfg.timeoutMs ?? 45000,
      enabled: cfg.enabled ?? true
    })
  } catch {
    // 拦截器统一提示
  } finally {
    loading.value = false
  }
}

async function onSave() {
  saving.value = true
  try {
    await saveAiConfig({
      provider: form.provider || undefined,
      apiUrl: form.apiUrl,
      model: form.model,
      apiKey: form.apiKey || undefined,
      temperature: form.temperature,
      maxTokens: form.maxTokens,
      timeoutMs: form.timeoutMs,
      enabled: form.enabled
    })
    ElMessage.success('已保存，最多 60 秒后生效')
    form.apiKey = ''
    await loadAll()
  } catch {
    // 拦截器统一提示
  } finally {
    saving.value = false
  }
}

async function onTest() {
  testing.value = true
  try {
    const result = await testAiConnection()
    if (result.ok) {
      ElMessage.success(`连接正常：${result.latencyMs}ms，模型回复「${result.reply ?? ''}」`)
    } else {
      ElMessage.error(`连接失败（${result.code ?? '-'}）：${result.error ?? '未知错误'}`)
    }
    await loadAll()
  } catch {
    // 拦截器统一提示
  } finally {
    testing.value = false
  }
}

async function onTabChange(name: string | number) {
  if (name === 'calls') {
    try {
      calls.value = await listAiCalls(50)
    } catch {
      // 拦截器统一提示
    }
  }
}

async function onReloadPrompts() {
  promptLoading.value = true
  try {
    prompts.value = await reloadPrompts()
    ElMessage.success(`提示词已重载，共 ${prompts.value.length} 个模板`)
  } catch {
    // 拦截器统一提示
  } finally {
    promptLoading.value = false
  }
}

onMounted(loadAll)
</script>

<style scoped>
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.header-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
.title {
  font-weight: 600;
  margin-right: 8px;
}
.sub,
.hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.hint {
  margin-left: 8px;
}
.mb {
  margin-bottom: 14px;
}
.form {
  max-width: 760px;
}
.stats {
  display: flex;
  gap: 32px;
  margin-bottom: 16px;
}
.stat {
  display: flex;
  flex-direction: column;
}
.stat-value {
  font-size: 22px;
  font-weight: 600;
}
.stat-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.drawer-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}
</style>