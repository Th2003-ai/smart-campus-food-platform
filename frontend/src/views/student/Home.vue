<template>
  <div class="page home">
    <!-- 顶部欢迎区 -->
    <section class="hero">
      <div class="hero-main">
        <div class="hero-greeting">今天想吃点什么？</div>
        <div class="hero-sub">校园专送 · 预计 30 分钟送到宿舍楼下</div>
        <div class="hero-actions">
          <el-button type="primary" round @click="router.push('/student/ai-order')">✨ AI 帮我点</el-button>
          <el-button round @click="router.push('/student/orders')">查看我的订单</el-button>
        </div>
      </div>
      <div class="hero-side">
        <div class="hero-chip">🎓 校园专送</div>
        <div class="hero-chip">🚀 超时赔付</div>
        <div class="hero-chip">🎁 满 20 减 3</div>
      </div>
    </section>

    <!-- 分类宫格 -->
    <section class="cats">
      <button v-for="cat in quickCats" :key="cat.label" class="cat" @click="onCategory(cat)">
        <span class="cat-icon">{{ cat.icon }}</span>
        <span class="cat-label">{{ cat.label }}</span>
      </button>
    </section>

    <!-- AI 推荐 -->
    <section v-if="recommendDishes.length" class="panel">
      <div class="panel-head">
        <h3>为你推荐</h3>
        <span class="hint">{{ recommendReason || '根据你的饮食档案推荐' }}</span>
      </div>
      <div class="dish-row">
        <article
          v-for="dish in recommendDishes"
          :key="dish.id"
          class="dish-card"
          @click="router.push(`/student/dish/${dish.id}`)"
        >
          <div class="dish-thumb">
            <el-image :src="dishCover(dish)" fit="cover" class="thumb-img">
              <template #error><div class="thumb-placeholder">🍽</div></template>
            </el-image>
          </div>
          <div class="dish-body">
            <div class="dish-name">{{ dish.dishName }}</div>
            <div class="dish-meta">
              <span class="price">¥{{ money(dish.price) }}</span>
              <span class="muted">月售 {{ dish.monthlySales ?? 0 }}</span>
            </div>
          </div>
        </article>
      </div>
    </section>

    <!-- 实时热度（Flink 30 秒窗口 -> Redis ZSet） -->
    <section v-if="hotDishes.length" class="panel">
      <div class="panel-head">
        <h3>大家都在点 <span class="live-dot">实时</span></h3>
        <span class="hint">Flink 30 秒窗口统计，30 秒自动刷新</span>
      </div>
      <div class="dish-row">
        <article
          v-for="(item, i) in hotDishes"
          :key="String(item.dishId)"
          class="dish-card"
          @click="router.push(`/student/dish/${item.dishId}`)"
        >
          <div class="dish-thumb">
            <el-image :src="dishCover(item)" fit="cover" class="thumb-img">
              <template #error><div class="thumb-placeholder">🍽</div></template>
            </el-image>
            <span class="rank-badge" :class="{ top: i < 3 }">{{ i + 1 }}</span>
          </div>
          <div class="dish-body">
            <div class="dish-name">{{ item.dishName || '菜品已下架' }}</div>
            <div class="dish-meta">
              <span class="price">¥{{ money(Number(item.price ?? 0)) }}</span>
              <span class="muted">热度 {{ item.heat }}</span>
            </div>
          </div>
        </article>
      </div>
    </section>

    <!-- 附近商家 -->
    <section id="shops" class="panel">
      <div class="panel-head">
        <h3>附近商家</h3>
        <el-select v-model="sortBy" size="small" style="width: 120px">
          <el-option label="按销量" value="sales" />
          <el-option label="按评分" value="score" />
        </el-select>
      </div>

      <el-empty v-if="!loading && !shops.length" description="暂无营业中的店铺" />
      <div v-else v-loading="loading" class="shop-list">
        <article
          v-for="shop in sortedShops"
          :key="shop.id"
          class="shop-card"
          @click="router.push(`/student/shop/${shop.id}`)"
        >
          <div class="shop-thumb">
            <el-image v-if="shop.logo" :src="shop.logo" fit="cover" class="thumb-img" />
            <div v-else class="thumb-placeholder">🏪</div>
          </div>
          <div class="shop-body">
            <div class="shop-title-row">
              <span class="shop-name">{{ shop.shopName }}</span>
              <el-tag v-if="shop.businessStatus !== 1" type="info" size="small">休息中</el-tag>
            </div>
            <div class="shop-meta">
              <span class="score">★ {{ shop.score ?? '-' }}</span>
              <span class="muted">月售 {{ shop.monthlySales ?? 0 }}</span>
              <span v-if="shop.deliveryTime" class="muted">约 {{ shop.deliveryTime }} 分钟</span>
            </div>
            <div class="shop-meta muted">
              起送 ¥{{ money(shop.minPrice) }} · 配送 ¥{{ money(shop.deliveryFee) }}
            </div>
          </div>
          <el-button type="primary" round size="small" class="shop-cta" @click.stop="router.push(`/student/shop/${shop.id}`)">
            进店
          </el-button>
        </article>
      </div>

      <el-pagination
        v-if="page.total > page.pageSize"
        v-model:current-page="page.pageNum"
        :page-size="page.pageSize"
        :total="page.total"
        layout="prev, pager, next"
        class="pager"
        @current-change="loadShops"
      />
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'

import { recommend } from '@/api/ai'
import { flinkHotBehaviors } from '@/api/behavior'
import type { Dish } from '@/api/dish'
import { listShops, type Shop } from '@/api/shop'
import { money } from '@/utils/dict'
import { dishCover } from '@/utils/image'

const router = useRouter()

const keyword = ref('')
const sortBy = ref('sales')
const shops = ref<Shop[]>([])
const loading = ref(false)
const page = reactive({ pageNum: 1, pageSize: 8, total: 0 })

const recommendDishes = ref<Dish[]>([])
const recommendReason = ref('')

/** Flink 实时热度榜（30 秒窗口），字段：dishId/dishName/price/image/heat */
interface HotDish {
  dishId: string
  dishName?: string
  price?: number
  image?: string | null
  heat?: number
}
const hotDishes = ref<HotDish[]>([])
let hotTimer: ReturnType<typeof setInterval> | undefined

async function loadFlinkHot() {
  try {
    hotDishes.value = (await flinkHotBehaviors(8)) as unknown as HotDish[]
  } catch {
    // 热度榜属于可降级内容：Flink/Redis 没起就不显示，不影响首页
  }
}

/** 快捷分类：点击后跳到搜索页；keyword 为空则滚到店铺列表 */
const quickCats = [
  { icon: '🍚', label: '盖饭', keyword: '盖饭' },
  { icon: '🍜', label: '面食', keyword: '面' },
  { icon: '🍔', label: '快餐', keyword: '汉堡' },
  { icon: '🍢', label: '小吃', keyword: '小吃' },
  { icon: '🥤', label: '饮品', keyword: '奶茶' },
  { icon: '🍰', label: '甜点', keyword: '甜' },
  { icon: '🥗', label: '轻食', keyword: '沙拉' },
  { icon: '🧭', label: '全部', keyword: '' }
]

const sortedShops = computed(() => {
  const list = [...shops.value]
  if (sortBy.value === 'score') {
    return list.sort((a, b) => (b.score ?? 0) - (a.score ?? 0))
  }
  return list.sort((a, b) => (b.monthlySales ?? 0) - (a.monthlySales ?? 0))
})

function onCategory(cat: { label: string; keyword: string }) {
  if (!cat.keyword) {
    document.getElementById('shops')?.scrollIntoView({ behavior: 'smooth' })
    return
  }
  router.push({ path: '/student/search', query: { keyword: cat.keyword } })
}

async function loadShops() {
  loading.value = true
  try {
    const res = await listShops({
      keyword: keyword.value.trim() || undefined,
      pageNum: page.pageNum,
      pageSize: page.pageSize
    })
    shops.value = res.list
    page.total = res.total
  } catch {
    // 拦截器已统一提示
  } finally {
    loading.value = false
  }
}

/** AI 推荐位属于可降级内容：失败就不展示，不影响首页其它部分 */
async function loadRecommend() {
  try {
    const res = await recommend('HOME', 6)
    recommendDishes.value = (res.dishes as Dish[]) || []
    recommendReason.value = (res.reason as string) || ''
  } catch {
    recommendDishes.value = []
  }
}

function reload() {
  page.pageNum = 1
  loadShops()
}

onMounted(() => {
  loadShops()
  loadRecommend()
  loadFlinkHot()
  hotTimer = setInterval(loadFlinkHot, 30_000)
})

onBeforeUnmount(() => {
  if (hotTimer) {
    clearInterval(hotTimer)
  }
})
</script>

<style scoped>
.home {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

/* ---------- 欢迎区 ---------- */
.hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  padding: 26px 28px;
  border-radius: 18px;
  background: linear-gradient(120deg, #eef3ff 0%, #f7f9ff 60%, #ffffff 100%);
  border: 1px solid #e6ecfb;
}
.hero-greeting {
  font-size: 26px;
  font-weight: 700;
  letter-spacing: 0.5px;
}
.hero-sub {
  margin-top: 8px;
  color: #6b7280;
  font-size: 14px;
}
.hero-actions {
  display: flex;
  gap: 10px;
  margin-top: 18px;
}
.hero-side {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.hero-chip {
  padding: 6px 12px;
  border-radius: 999px;
  background: #fff;
  border: 1px solid #e6ecfb;
  color: #4b5563;
  font-size: 12px;
  white-space: nowrap;
}

/* ---------- 分类宫格 ---------- */
.cats {
  display: grid;
  grid-template-columns: repeat(8, minmax(0, 1fr));
  gap: 10px;
  padding: 16px;
  background: #fff;
  border-radius: 16px;
  border: 1px solid #eef0f3;
}
.cat {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 8px 4px;
  border: none;
  background: transparent;
  border-radius: 12px;
  cursor: pointer;
  transition: background 0.15s;
}
.cat:hover {
  background: #f5f7fb;
}
.cat-icon {
  font-size: 24px;
}
.cat-label {
  font-size: 12px;
  color: #4b5563;
}

/* ---------- 通用面板 ---------- */
.panel {
  padding: 18px 20px;
  background: #fff;
  border-radius: 16px;
  border: 1px solid #eef0f3;
}
.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
}
.panel-head h3 {
  margin: 0;
  font-size: 17px;
  font-weight: 700;
}
.hint {
  font-size: 12px;
  color: #9aa0a6;
}

/* ---------- 推荐菜品 ---------- */
.dish-row {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 12px;
}
.dish-card {
  border: 1px solid #eef0f3;
  border-radius: 12px;
  overflow: hidden;
  cursor: pointer;
  transition: box-shadow 0.2s, transform 0.2s;
}
.dish-card:hover {
  box-shadow: 0 8px 20px rgba(31, 35, 41, 0.08);
  transform: translateY(-1px);
}
.dish-thumb {
  height: 96px;
  background: #f5f7fa;
  position: relative;
}
/* 实时热度：右上角「实时」小标 + 左上角排名徽标 */
.live-dot {
  display: inline-block;
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 8px;
  background: #ff5a1f;
  color: #fff;
  font-size: 11px;
  font-weight: 600;
  vertical-align: middle;
}
.rank-badge {
  position: absolute;
  top: 6px;
  left: 6px;
  min-width: 20px;
  height: 20px;
  line-height: 20px;
  text-align: center;
  border-radius: 10px;
  background: rgba(31, 35, 41, 0.55);
  color: #fff;
  font-size: 12px;
  font-weight: 700;
}
.rank-badge.top {
  background: #ff5a1f;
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
  font-size: 26px;
}
.dish-body {
  padding: 8px 10px 10px;
}
.dish-name {
  font-size: 14px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dish-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 4px;
  font-size: 12px;
}
.price {
  color: #ff5a1f;
  font-weight: 700;
}

/* ---------- 商家列表 ---------- */
.shop-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 80px;
}
.shop-card {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 14px;
  border: 1px solid #eef0f3;
  border-radius: 14px;
  cursor: pointer;
  transition: box-shadow 0.2s, border-color 0.2s;
}
.shop-card:hover {
  border-color: #dbe4ff;
  box-shadow: 0 8px 20px rgba(31, 35, 41, 0.06);
}
.shop-thumb {
  width: 72px;
  height: 72px;
  flex-shrink: 0;
  border-radius: 12px;
  overflow: hidden;
  background: #f5f7fa;
}
.shop-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.shop-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
.shop-name {
  font-size: 16px;
  font-weight: 700;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.shop-meta {
  display: flex;
  gap: 10px;
  font-size: 12px;
}
.score {
  color: #ff8f1f;
  font-weight: 600;
}
.shop-cta {
  flex-shrink: 0;
}
.muted {
  color: #9aa0a6;
}
.pager {
  margin-top: 16px;
  justify-content: center;
}

@media (max-width: 900px) {
  .hero {
    flex-direction: column;
    align-items: flex-start;
    padding: 20px;
  }
  .hero-greeting {
    font-size: 22px;
  }
  .hero-side {
    flex-direction: row;
    flex-wrap: wrap;
  }
  .cats {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
  .shop-cta {
    display: none;
  }
}
</style>
