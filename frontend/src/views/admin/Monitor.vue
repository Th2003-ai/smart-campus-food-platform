<template>
  <div class="monitor">
    <el-alert
      v-if="!cache.up"
      type="error"
      :closable="false"
      title="Redis 不可用，命中率无法统计（后端会降级直查数据库）"
      class="mb"
    />

    <el-row :gutter="12">
      <el-col :span="6">
        <el-card shadow="never" class="stat">
          <div class="label">缓存命中率</div>
          <div class="value">{{ cache.hitRate === null ? '—' : cache.hitRate + '%' }}</div>
          <div class="sub">命中 {{ cache.hits }} / 未命中 {{ cache.misses }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="stat">
          <div class="label">Redis 键数量</div>
          <div class="value">{{ cache.keys }}</div>
          <div class="sub">内存 {{ cache.usedMemoryKb }} KB / 连接 {{ cache.clients }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="stat">
          <div class="label">MySQL 累计 SELECT</div>
          <div class="value">{{ cache.comSelect }}</div>
          <div class="sub">本次打开页面以来 +{{ comSelectDelta }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="stat">
          <div class="label">热榜条数</div>
          <div class="value">{{ hot.length }}</div>
          <div class="sub">{{ updatedAt }} 刷新（每 3 秒）</div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="12" class="mt">
      <el-col :span="12">
        <el-card shadow="never">
          <template #header>
            <span>热门菜品 Top{{ hot.length }}（来源：<code>cache:dish:hot</code>）</span>
          </template>
          <div ref="chartEl" class="chart"></div>
        </el-card>
      </el-col>
      <el-col :span="12">
        <el-card shadow="never">
          <template #header><span>抢单时间线（来源：<code>grab_log</code>，一成一败）</span></template>
          <el-table :data="grab" size="small" height="320" empty-text="还没有抢单记录">
            <el-table-column prop="time" label="时间" width="90" />
            <el-table-column prop="orderNo" label="订单号" min-width="180" />
            <el-table-column label="骑手" min-width="170">
              <template #default="{ row }">{{ shortId(row.riderId) }}</template>
            </el-table-column>
            <el-table-column label="结果" width="90">
              <template #default="{ row }">
                <el-tag :type="row.result === 1 ? 'success' : 'danger'" size="small">
                  {{ row.result === 1 ? '抢到' : '手慢了' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="failReason" label="失败原因" min-width="140" show-overflow-tooltip />
          </el-table>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, reactive, ref } from 'vue'
import * as echarts from 'echarts'

import { monitorOverview, type GrabRow, type HotDish } from '@/api/monitor'

const chartEl = ref<HTMLDivElement | null>(null)
const hot = ref<HotDish[]>([])
const grab = ref<GrabRow[]>([])
const updatedAt = ref('—')
const comSelectDelta = ref(0)

const cache = reactive({
  up: true,
  hits: 0,
  misses: 0,
  hitRate: null as number | null,
  keys: 0,
  usedMemoryKb: 0,
  clients: 0,
  comSelect: 0
})

let chart: echarts.ECharts | null = null
let timer: number | undefined
let firstComSelect: number | null = null

function shortId(id: string | null) {
  return id ? id.slice(-6) : '—'
}

function renderChart() {
  if (!chartEl.value) return
  chart = chart || echarts.init(chartEl.value)
  const rows = [...hot.value].reverse() // 横向柱状图：高的在上
  chart.setOption({
    grid: { left: 8, right: 24, top: 8, bottom: 8, containLabel: true },
    tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
    xAxis: { type: 'value', name: '下单次数' },
    yAxis: { type: 'category', data: rows.map((r) => r.dishName) },
    series: [
      {
        type: 'bar',
        data: rows.map((r) => r.score),
        barWidth: 14,
        itemStyle: { color: '#c0392b', borderRadius: [0, 4, 4, 0] },
        label: { show: true, position: 'right' }
      }
    ]
  })
}

async function load() {
  try {
    const data = await monitorOverview(hot.value.length || 8)
    Object.assign(cache, data.cache)
    hot.value = data.hot
    grab.value = data.grab
    if (firstComSelect === null) firstComSelect = data.cache.comSelect
    comSelectDelta.value = Math.max(data.cache.comSelect - (firstComSelect ?? 0), 0)
    updatedAt.value = new Date().toLocaleTimeString()
    renderChart()
  } catch {
    // 网络波动不打断轮询，下一轮继续
  }
}

onMounted(async () => {
  await load()
  timer = window.setInterval(load, 3000)
  window.addEventListener('resize', resize)
})

onUnmounted(() => {
  if (timer) window.clearInterval(timer)
  window.removeEventListener('resize', resize)
  chart?.dispose()
  chart = null
})

function resize() {
  chart?.resize()
}
</script>

<style scoped>
.monitor {
  padding: 4px;
}
.mb {
  margin-bottom: 12px;
}
.mt {
  margin-top: 12px;
}
.stat .label {
  color: #909399;
  font-size: 13px;
}
.stat .value {
  font-size: 26px;
  font-weight: 600;
  color: #c0392b;
  line-height: 1.4;
}
.stat .sub {
  color: #909399;
  font-size: 12px;
}
.chart {
  height: 320px;
}
</style>