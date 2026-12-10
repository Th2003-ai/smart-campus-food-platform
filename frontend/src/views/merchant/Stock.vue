<template>
  <div class="page stock">
    <div class="head">
      <div>
        <h2 class="page-title">库存管理</h2>
        <p class="sub">库存为 0 会自动下架；低于 10 份的菜品建议尽快补货</p>
      </div>
      <el-button :loading="loading" @click="loadAll">刷新</el-button>
    </div>

    <!-- KPI -->
    <div class="kpis">
      <div class="kpi">
        <span class="kpi-label">菜品总数</span>
        <span class="kpi-value">{{ dishes.length }}</span>
      </div>
      <div class="kpi warn">
        <span class="kpi-label">低库存（≤10）</span>
        <span class="kpi-value">{{ lowStock.length }}</span>
      </div>
      <div class="kpi danger">
        <span class="kpi-label">已售罄</span>
        <span class="kpi-value">{{ soldOut.length }}</span>
      </div>
      <div class="kpi">
        <span class="kpi-label">上架中</span>
        <span class="kpi-value">{{ onShelf.length }}</span>
      </div>
    </div>

    <section class="panel">
      <div class="toolbar">
        <el-input
          v-model="keyword"
          placeholder="搜索菜品名称"
          clearable
          class="search"
        />
        <el-switch v-model="onlyLow" active-text="只看低库存" />
        <span class="hint">共 {{ filtered.length }} 道菜</span>
      </div>

      <el-empty v-if="!loading && !filtered.length" description="没有符合条件的菜品" />
      <el-table v-else v-loading="loading" :data="filtered" style="width: 100%">
        <el-table-column label="菜品" min-width="220">
          <template #default="{ row }">
            <div class="dish-cell">
              <el-image :src="dishCover(row)" fit="cover" class="thumb">
                <template #error><div class="thumb-fallback">🍽</div></template>
              </el-image>
              <div class="dish-info">
                <div class="dish-name">{{ row.dishName }}</div>
                <div class="dish-tags">{{ row.tags || '—' }}</div>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="价格" width="100">
          <template #default="{ row }">¥{{ money(row.price) }}</template>
        </el-table-column>
        <el-table-column label="库存" width="190">
          <template #default="{ row }">
            <el-input-number
              v-model="row.stock"
              :min="0"
              :max="9999"
              size="small"
              @change="(val: number | undefined) => onStockChange(row, val)"
            />
          </template>
        </el-table-column>
        <el-table-column label="库存状态" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.stock <= 0" type="danger" size="small">售罄</el-tag>
            <el-tag v-else-if="row.stock <= 10" type="warning" size="small">偏低</el-tag>
            <el-tag v-else type="success" size="small">充足</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="上架状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
              {{ row.status === 1 ? '上架' : '下架' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="快捷操作" width="190" align="center">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="quickRefill(row, 20)">+20</el-button>
            <el-button link type="primary" size="small" @click="quickRefill(row, 50)">+50</el-button>
            <el-button link type="danger" size="small" @click="setSoldOut(row)">售罄</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'

import { listMyDishes, updateDishStock, type Dish } from '@/api/dish'
import { money } from '@/utils/dict'
import { dishCover } from '@/utils/image'

const loading = ref(false)
const dishes = ref<Dish[]>([])
const keyword = ref('')
const onlyLow = ref(false)

const lowStock = computed(() => dishes.value.filter((d) => (d.stock ?? 0) <= 10))
const soldOut = computed(() => dishes.value.filter((d) => (d.stock ?? 0) <= 0))
const onShelf = computed(() => dishes.value.filter((d) => d.status === 1))

const filtered = computed(() => {
  const kw = keyword.value.trim()
  return dishes.value
    .filter((d) => (onlyLow.value ? (d.stock ?? 0) <= 10 : true))
    .filter((d) => (kw ? d.dishName.includes(kw) : true))
})

async function loadAll() {
  loading.value = true
  try {
    dishes.value = await listMyDishes()
  } catch {
    // 拦截器统一提示
  } finally {
    loading.value = false
  }
}

async function onStockChange(row: Dish, val: number | undefined) {
  const next = Number(val ?? 0)
  try {
    await updateDishStock(row.id, next)
    ElMessage.success(`${row.dishName} 库存已改为 ${next}`)
    if (next === 0 && row.status === 1) {
      row.status = 0
    }
  } catch {
    await loadAll()
  }
}

async function quickRefill(row: Dish, add: number) {
  const next = (row.stock ?? 0) + add
  row.stock = next
  await onStockChange(row, next)
}

async function setSoldOut(row: Dish) {
  row.stock = 0
  await onStockChange(row, 0)
}

onMounted(loadAll)
</script>

<style scoped>
.stock {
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
  padding: 16px 18px;
  border-radius: 16px;
  background: #fff;
  border: 1px solid #eef0f3;
}
.kpi.warn {
  background: #fffaf0;
  border-color: #fbe7c6;
}
.kpi.danger {
  background: #fff5f5;
  border-color: #fbd5d5;
}
.kpi-label {
  color: #7b818a;
  font-size: 13px;
}
.kpi-value {
  font-size: 24px;
  font-weight: 700;
}
.panel {
  padding: 18px 20px;
  background: #fff;
  border: 1px solid #eef0f3;
  border-radius: 16px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 14px;
}
.search {
  width: 260px;
}
.hint {
  color: #9aa0a6;
  font-size: 12px;
  margin-left: auto;
}
.dish-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}
.thumb {
  width: 48px;
  height: 48px;
  border-radius: 10px;
  background: #f5f7fa;
  flex-shrink: 0;
}
.thumb-fallback {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}
.dish-name {
  font-weight: 600;
}
.dish-tags {
  margin-top: 2px;
  color: #9aa0a6;
  font-size: 12px;
}
@media (max-width: 1100px) {
  .kpis {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .toolbar {
    flex-wrap: wrap;
  }
}
</style>
