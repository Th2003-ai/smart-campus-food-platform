<template>
  <div class="page analytics">
    <div class="head">
      <div>
        <h2 class="page-title">经营分析</h2>
        <p class="sub">近 7 天订单与销售额走势，帮你判断备货和排班</p>
      </div>
      <el-button :loading="loading" @click="loadAll">刷新数据</el-button>
    </div>

    <!-- KPI -->
    <div class="kpis">
      <div class="kpi">
        <span class="kpi-label">今日订单</span>
        <span class="kpi-value">{{ stats.todayOrders }}</span>
      </div>
      <div class="kpi">
        <span class="kpi-label">今日销售额</span>
        <span class="kpi-value">¥{{ money(stats.todaySales) }}</span>
      </div>
      <div class="kpi">
        <span class="kpi-label">累计销售额</span>
        <span class="kpi-value">¥{{ money(stats.totalSales) }}</span>
      </div>
      <div class="kpi">
        <span class="kpi-label">进行中订单</span>
        <span class="kpi-value">{{ inProgress }}</span>
      </div>
    </div>

    <div class="grid">
      <!-- 趋势图 -->
      <section class="panel chart-panel">
        <div class="panel-head">
          <h3>近 7 天趋势</h3>
          <span class="hint">柱：订单量　线：销售额</span>
        </div>
        <div ref="chartRef" class="chart"></div>
      </section>

      <!-- 订单状态分布 -->
      <section class="panel">
        <div class="panel-head">
          <h3>订单状态分布</h3>
        </div>
        <div class="status-list">
          <div v-for="item in statusList" :key="item.label" class="status-row">
            <span class="status-label">{{ item.label }}</span>
            <el-progress
              :percentage="percent(item.value)"
              :stroke-width="10"
              :show-text="false"
              :color="item.color"
            />
            <span class="status-value">{{ item.value }}</span>
          </div>
        </div>
        <div class="tip">数据来自商户订单统计接口，进入页面时实时查询。</div>
      </section>

      <!-- 热销榜 -->
      <section class="panel wide">
        <div class="panel-head">
          <h3>店内热销 Top 5</h3>
          <span class="hint">近 30 天成交件数（Redis 缓存 5 分钟）</span>
        </div>
        <el-empty v-if="!loading && !hot.length" description="还没有成交数据" />
        <ol v-else class="hot-list">
          <li v-for="(item, index) in hot" :key="item.dishId" class="hot-item">
            <span class="rank" :class="{ top: index < 3 }">{{ index + 1 }}</span>
            <span class="hot-name">{{ item.dishName }}</span>
            <span class="hot-qty">{{ item.qty }} 份</span>
          </li>
        </ol>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import * as echarts from 'echarts'

import { getShopTopDishes } from '@/api/dish'
import { getShopStats, getShopTrend } from '@/api/order'
import { money } from '@/utils/dict'

const loading = ref(false)
const chartRef = ref<HTMLDivElement | null>(null)
let chart: echarts.ECharts | null = null

const stats = reactive({
  todayOrders: 0,
  todaySales: 0,
  totalSales: 0,
  pendingCount: 0,
  preparingCount: 0,
  pickingCount: 0,
  deliveringCount: 0
})

const trend = ref<Array<{ date: string; orders: number; sales: number }>>([])
const hot = ref<Array<{ dishId: string; dishName: string; qty: number }>>([])

const inProgress = computed(
  () =>
    stats.pendingCount +
    stats.preparingCount +
    stats.pickingCount +
    stats.deliveringCount
)

const statusList = computed(() => [
  { label: '待接单', value: stats.pendingCount, color: '#f59e0b' },
  { label: '备餐中', value: stats.preparingCount, color: '#2f6bff' },
  { label: '待取餐', value: stats.pickingCount, color: '#8b5cf6' },
  { label: '配送中', value: stats.deliveringCount, color: '#10b981' }
])

const statusTotal = computed(() =>
  statusList.value.reduce((sum, item) => sum + item.value, 0)
)

function percent(value: number) {
  if (!statusTotal.value) {
    return 0
  }
  return Math.round((value / statusTotal.value) * 100)
}

function num(v: unknown): number {
  const n = Number(v)
  return Number.isFinite(n) ? n : 0
}

function renderChart() {
  if (!chartRef.value) {
    return
  }
  chart = chart ?? echarts.init(chartRef.value)
  chart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: ['订单量', '销售额'], right: 0, top: 0, icon: 'roundRect' },
    grid: { left: 8, right: 8, top: 36, bottom: 8, containLabel: true },
    xAxis: {
      type: 'category',
      data: trend.value.map((d) => d.date.slice(5)),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: '#e5e7eb' } }
    },
    yAxis: [
      { type: 'value', name: '单', splitLine: { lineStyle: { color: '#f1f3f6' } } },
      { type: 'value', name: '元', splitLine: { show: false } }
    ],
    series: [
      {
        name: '订单量',
        type: 'bar',
        barWidth: 18,
        itemStyle: { color: '#c7d7ff', borderRadius: [6, 6, 0, 0] },
        data: trend.value.map((d) => num(d.orders))
      },
      {
        name: '销售额',
        type: 'line',
        yAxisIndex: 1,
        smooth: true,
        symbolSize: 6,
        lineStyle: { width: 3, color: '#2f6bff' },
        itemStyle: { color: '#2f6bff' },
        areaStyle: { color: 'rgba(47,107,255,0.08)' },
        data: trend.value.map((d) => num(d.sales))
      }
    ]
  })
}

function onResize() {
  chart?.resize()
}

async function loadAll() {
  loading.value = true
  try {
    const data = await getShopStats()
    stats.todayOrders = num(data.todayOrders)
    stats.todaySales = num(data.todaySales)
    stats.totalSales = num(data.totalSales)
    stats.pendingCount = num(data.pendingCount)
    stats.preparingCount = num(data.preparingCount)
    stats.pickingCount = num(data.pickingCount)
    stats.deliveringCount = num(data.deliveringCount)
    trend.value = await getShopTrend(7).catch(() => [])
    hot.value = await getShopTopDishes(30, 5).catch(() => [])
    renderChart()
  } catch {
    // 拦截器统一提示（例如商户未通过审核）
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadAll()
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  chart?.dispose()
  chart = null
})
</script>

<style scoped>
.analytics {
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
}
.head .page-title {
  margin: 0;
}
.sub {
  margin: 6px 0 0;
  color: #8a8f99;
  font-size: 13px;
}
.kpis {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}
.kpi {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 18px 20px;
  border-radius: 16px;
  background: linear-gradient(160deg, #f7f9ff, #ffffff);
  border: 1px solid #e8edf9;
}
.kpi-label {
  color: #7b818a;
  font-size: 13px;
}
.kpi-value {
  font-size: 26px;
  font-weight: 700;
  color: #1f2329;
}
.grid {
  display: grid;
  grid-template-columns: 2fr 1fr;
  gap: 16px;
}
.panel {
  padding: 18px 20px;
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 16px;
}
.panel.wide {
  grid-column: 1 / -1;
}
.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
.panel-head h3 {
  margin: 0;
  font-size: 16px;
}
.hint {
  color: #9aa0a6;
  font-size: 12px;
}
.chart {
  width: 100%;
  height: 300px;
}
.status-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding-top: 6px;
}
.status-row {
  display: grid;
  grid-template-columns: 52px 1fr 32px;
  align-items: center;
  gap: 10px;
}
.status-label {
  color: #5b6168;
  font-size: 13px;
}
.status-value {
  text-align: right;
  font-weight: 600;
  font-size: 13px;
}
.tip {
  margin-top: 18px;
  color: #9aa0a6;
  font-size: 12px;
  line-height: 1.6;
}
.hot-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.hot-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  border-radius: 12px;
  background: #f8fafc;
}
.rank {
  width: 22px;
  height: 22px;
  line-height: 22px;
  text-align: center;
  border-radius: 6px;
  background: #e5e9f2;
  color: #6b7280;
  font-size: 12px;
  font-weight: 700;
}
.rank.top {
  background: #fff1e6;
  color: #ff7a1a;
}
.hot-name {
  flex: 1;
  font-size: 14px;
}
.hot-qty {
  color: #6b7280;
  font-size: 13px;
}

@media (max-width: 1100px) {
  .kpis {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .grid {
    grid-template-columns: 1fr;
  }
}
</style>
