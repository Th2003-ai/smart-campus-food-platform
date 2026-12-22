<template>
  <div class="shell" :class="{ 'has-sidebar': hasSidebar, 'is-wide': isWide }">
    <!-- 工作台侧栏：商户 / 管理 -->
    <aside v-if="hasSidebar" class="shell-aside">
      <div class="aside-brand" @click="goHome">
        <span class="brand-dot"></span>校园外卖
      </div>
      <div class="aside-portal">{{ portalLabel }}</div>
      <nav class="aside-nav">
        <router-link
          v-for="item in navItems"
          :key="item.path"
          :to="item.path"
          class="aside-item"
          :class="{ active: isActive(item.path) }"
        >
          <span class="aside-icon">{{ item.icon }}</span>
          <span>{{ item.label }}</span>
          <span v-if="badgeOf(item.path)" class="nav-badge">{{ badgeOf(item.path) }}</span>
        </router-link>
      </nav>
      <div class="aside-foot">
        <span class="user-name">{{ userStore.nickname || '用户' }}</span>
        <el-button link type="danger" @click="onLogout">退出</el-button>
      </div>
    </aside>

    <div class="shell-body">
      <header class="shell-header">
        <div class="header-left">
          <div v-if="!hasSidebar" class="brand" @click="goHome">
            校园外卖
            <span class="brand-tag">{{ portalLabel }}</span>
          </div>
          <div v-else class="crumb">
            <span class="crumb-portal">{{ portalLabel }}</span>
            <span class="crumb-sep">/</span>
            <span class="crumb-page">{{ route.meta.title || '' }}</span>
          </div>
          <div v-if="isStudent" class="location">📍 成龙校区</div>
        </div>

        <div v-if="isStudent" class="header-search">
          <el-input
            v-model="keyword"
            placeholder="搜索商家、菜品，回车确认"
            round
            clearable
            @keyup.enter="onSearch"
          >
            <template #prefix><span class="search-icon">🔍</span></template>
          </el-input>
          <el-button type="primary" round @click="onSearch">搜索</el-button>
        </div>

          <nav v-if="!hasSidebar" class="header-nav">
            <router-link
              v-for="item in navItems"
            :key="item.path"
            :to="item.path"
            class="nav-item"
            :class="{ active: isActive(item.path) }"
          >
            {{ item.label }}
              <span v-if="badgeOf(item.path)" class="nav-badge">{{ badgeOf(item.path) }}</span>
            </router-link>
          </nav>

          <!-- 手机端替代侧边栏的横向导航（桌面端隐藏） -->
          <nav v-if="hasSidebar" class="header-nav sidebar-mobile-nav">
            <router-link
              v-for="item in navItems"
              :key="item.path"
              :to="item.path"
              class="nav-item"
              :class="{ active: isActive(item.path) }"
            >
              {{ item.label }}
              <span v-if="badgeOf(item.path)" class="nav-badge">{{ badgeOf(item.path) }}</span>
            </router-link>
          </nav>

        <div class="header-actions">
          <el-dropdown v-if="multiRole" @command="onSwitchRole">
            <span class="user-chip">切换身份 ▾</span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item
                  v-for="role in userStore.roleOptions"
                  :key="role.code"
                  :command="role.code"
                  :disabled="role.code === userStore.role"
                >
                  {{ role.name }} · {{ portalText(role.portal) }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <template v-if="isRider">
            <el-switch
              v-model="online"
              active-text="接单中"
              inactive-text="休息中"
              @change="onWorkStatusChange"
            />
          </template>

          <el-badge v-if="isStudent" :value="cartStore.items.length" :hidden="cartStore.items.length === 0">
            <el-button text @click="router.push('/student/cart')">🛒 购物车</el-button>
          </el-badge>

          <el-dropdown v-if="hasSidebar" @command="onCommand">
            <span class="user-chip">
              {{ userStore.nickname || '用户' }}
              <span class="caret">▾</span>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="home">回到首页</el-dropdown-item>
                <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-button v-else text @click="onLogout">退出</el-button>
        </div>
      </header>

      <main class="shell-main">
        <!-- AI 点餐页缓存：去菜品详情再回来，对话内容还在 -->
        <router-view v-slot="{ Component }">
          <keep-alive :include="['StudentAiOrder']">
            <component :is="Component" />
          </keep-alive>
        </router-view>
      </main>
    </div>

    <!-- 学生端底部导航（窄屏显示） -->
    <nav v-if="isStudent" class="tabbar">
      <router-link
        v-for="tab in tabs"
        :key="tab.path"
        :to="tab.path"
        class="tab-item"
        :class="{ active: isActive(tab.path) }"
      >
        <span class="tab-icon">{{ tab.icon }}</span>
        <span>{{ tab.label }}</span>
      </router-link>
    </nav>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch, watchEffect } from 'vue'
import { ElMessage, ElNotification } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'

import { updateWorkStatus } from '@/api/rider'
import { unreadSummary } from '@/api/chat'
import { getMyMenus } from '@/api/auth'
import { useCartStore } from '@/store/cart'
import { useUserStore } from '@/store/user'
import { OrderSocket } from '@/utils/websocket'

interface NavItem {
  label: string
  path: string
  icon: string
}

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const cartStore = useCartStore()
const socket = new OrderSocket()

const online = ref(true)
const keyword = ref('')
/** 未读消息总数（导航角标） */
const unread = ref(0)
let unreadTimer: ReturnType<typeof setInterval> | null = null

async function refreshUnread() {
  try {
    const summary = await unreadSummary()
    unread.value = summary.total || 0
  } catch {
    // 未登录或接口异常时忽略，不影响页面
  }
}

function badgeOf(path: string) {
  return path === '/student/messages' || path === '/admin/support' ? unread.value : 0
}

/** 多角色（可跨端）时才显示「切换身份」 */
const multiRole = computed(() => userStore.roleOptions.length > 1)

const PORTAL_TEXT: Record<string, string> = {
  STUDENT: '学生端',
  MERCHANT: '商户端',
  RIDER: '骑手端',
  ADMIN: '管理端'
}

function portalText(portal?: string) {
  if (!portal) {
    return ''
  }
  return PORTAL_TEXT[portal.toUpperCase()] || portal
}

async function onSwitchRole(code: string) {
  if (!code || code === userStore.role) {
    return
  }
  try {
    await userStore.switchRole(code)
    ElMessage.success(`已切换为${portalText(userStore.portal)}`)
    // 换 token/端后整页重载，避免残留旧端的页面状态
    window.location.hash = userStore.home
    window.location.reload()
  } catch {
    // 拦截器已提示
  }
}

const portal = computed(() => (userStore.currentPortal || '').toUpperCase())

// 主题切换：<html data-portal="student|merchant|rider|admin"> 决定整套配色（见 styles/theme.css）
watchEffect(() => {
  const key = (portal.value || 'student').toLowerCase()
  document.documentElement.dataset.portal = key
})

const isStudent = computed(() => portal.value === 'STUDENT')
const isRider = computed(() => portal.value === 'RIDER')
const hasSidebar = computed(() => portal.value === 'MERCHANT' || portal.value === 'ADMIN')
// 宽屏页面（如 AI 点餐两栏布局）不受 1200px 容器限制，避免右侧大片留白
const isWide = computed(() => route.meta?.wide === true)

const portalLabel = computed(() => {
  const map: Record<string, string> = {
    STUDENT: '学生端',
    MERCHANT: '商户工作台',
    RIDER: '骑手端',
    ADMIN: '管理后台'
  }
  return map[portal.value] || '工作台'
})

const NAV: Record<string, NavItem[]> = {
  STUDENT: [
    { label: '首页', path: '/student/home', icon: '🏠' },
    { label: 'AI 点餐', path: '/student/ai-order', icon: '✨' },
    { label: '拍照识菜', path: '/student/dish-recognize', icon: '📷' },
    { label: '语音点餐', path: '/student/voice', icon: '🎙️' },
    { label: '搜索', path: '/student/search', icon: '🔍' },
    { label: '我的订单', path: '/student/orders', icon: '📋' },
    { label: '售后服务', path: '/student/after-sales', icon: '🛠️' },
    { label: '饮食分析', path: '/student/diet-report', icon: '📊' },
    { label: '消息', path: '/student/messages', icon: '💬' },
    { label: '智能客服', path: '/student/chat', icon: '🤖' },
    { label: '个人中心', path: '/student/profile', icon: '👤' }
  ],
  MERCHANT: [
    { label: '经营概览', path: '/merchant/dashboard', icon: '📈' },
    { label: '经营分析', path: '/merchant/analytics', icon: '📊' },
    { label: '库存管理', path: '/merchant/stock', icon: '📦' },
    { label: '订单处理', path: '/merchant/orders', icon: '📋' },
    { label: '售后管理', path: '/merchant/after-sales', icon: '🛠️' },
    { label: '菜品管理', path: '/merchant/dishes', icon: '🍽' },
    { label: '评价管理', path: '/merchant/reviews', icon: '⭐' },
    { label: 'AI 经营助手', path: '/merchant/ai-report', icon: '✨' },
    { label: '店铺设置', path: '/merchant/shop', icon: '🏪' }
  ],
  RIDER: [
    { label: '抢单大厅', path: '/rider/hall', icon: '🏁' },
    { label: '配送中', path: '/rider/delivering', icon: '🛵' },
    { label: '历史订单', path: '/rider/history', icon: '📦' },
    { label: '我的收入', path: '/rider/income', icon: '💰' },
    { label: '个人中心', path: '/rider/profile', icon: '👤' }
  ],
  ADMIN: [
    { label: '任务中心', path: '/admin/tasks', icon: '⏱️' },
    { label: 'AI 配置', path: '/admin/ai-config', icon: '🤖' },
    { label: '数据看板', path: '/admin/dashboard', icon: '📊' },
    { label: '商户审核', path: '/admin/merchants', icon: '🏪' },
    { label: '骑手审核', path: '/admin/riders', icon: '🛵' },
    { label: '店铺管理', path: '/admin/shops', icon: '🏬' },
    { label: '知识库', path: '/admin/knowledge', icon: '📚' },
    { label: '客服工单', path: '/admin/tickets', icon: '🎫' },
    { label: '售后仲裁', path: '/admin/after-sales', icon: '🛠️' },
    { label: '客服工作台', path: '/admin/support', icon: '💬' },
    { label: '系统配置', path: '/admin/config', icon: '⚙️' },
    { label: '用户组权限', path: '/admin/groups', icon: '👥' },
    { label: '操作日志', path: '/admin/logs', icon: '📋' },
    { label: '运维看板', path: '/admin/monitor', icon: '📈' }
  ]
}

const navItems = computed<NavItem[]>(() => dynamicNav.value?.length ? dynamicNav.value : (NAV[portal.value] || NAV.STUDENT))

/** 动态菜单：从 sys_menu 读取当前角色启用的菜单；接口失败时回退本地 NAV */
const dynamicNav = ref<NavItem[] | null>(null)
const ICON_BY_PATH: Record<string, string> = {}
Object.values(NAV).flat().forEach((item) => { ICON_BY_PATH[item.path] = item.icon })
async function loadMenus() {
  try {
    const list = await getMyMenus()
    const items = list
      .filter((m) => m && m.path)
      .map((m) => ({
        label: m.menuName,
        path: m.path,
        icon: ICON_BY_PATH[m.path] || '•'
      }))
    dynamicNav.value = items.length ? items : null
  } catch {
    dynamicNav.value = null
  }
}
watch(portal, () => { loadMenus() }, { immediate: true })

const tabs = [
  { label: '首页', path: '/student/home', icon: '🏠' },
  { label: '订单', path: '/student/orders', icon: '📋' },
  { label: '购物车', path: '/student/cart', icon: '🛒' },
  { label: '我的', path: '/student/profile', icon: '👤' }
]

function isActive(path: string) {
  return route.path === path || route.path.startsWith(path + '/')
}

function goHome() {
  router.push(userStore.home)
}

function onSearch() {
  const kw = keyword.value.trim()
  router.push({ path: '/student/search', query: kw ? { keyword: kw } : {} })
}

async function onWorkStatusChange(value: boolean | string | number) {
  const status = value ? 1 : 0
  try {
    await updateWorkStatus(status)
    ElMessage.success(status === 1 ? '已上线，可以接单了' : '已离线，不再接收新单提醒')
  } catch {
    online.value = !status
  }
}

async function onCommand(command: string) {
  if (command === 'home') {
    goHome()
  } else if (command === 'logout') {
    await onLogout()
  }
}

async function onLogout() {
  await userStore.logout()
  router.push('/login')
}

onMounted(() => {
  refreshUnread()
  unreadTimer = setInterval(refreshUnread, 20000)
  socket.on('CHAT', () => refreshUnread())
  if (isStudent.value) {
    cartStore.refresh()
    socket.on('ORDER_STATUS', () => cartStore.refresh())
  }
  if (portal.value === 'MERCHANT') {
    socket.on('NEW_ORDER', (data: { orderNo?: string }) => {
      ElNotification({
        title: '有新订单',
        message: `订单号 ${data?.orderNo || ''}，请及时接单`,
        type: 'warning'
      })
    })
  }
  if (isRider.value) {
    socket.on('GRAB_ORDER', (data: { orderNo?: string }) => {
      ElNotification({ title: '有新订单可抢', message: `订单号 ${data?.orderNo || ''}`, type: 'success' })
    })
  }
  socket.connect()
})

onUnmounted(() => {
  if (unreadTimer) {
    clearInterval(unreadTimer)
    unreadTimer = null
  }
  socket.close()
})
</script>

<style scoped>
.shell {
  display: flex;
  min-height: 100vh;
  /* 底色由 body 的主题渐变提供（styles/theme.css），这里不要再盖一层纯色 */
  background: transparent;
}

/* ---------------- 侧栏（商户 / 管理） ---------------- */
  .shell-aside {
  width: 216px;
  flex: 0 0 216px;
  background: var(--shell-aside-bg, #fff);
  color: var(--shell-aside-text, inherit);
  border-right: 1px solid var(--shell-border, #eef0f3);
  display: flex;
  flex-direction: column;
  position: sticky;
  top: 0;
  height: 100vh;
}
.aside-brand {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 60px;
  padding: 0 18px;
  font-size: 18px;
  font-weight: 700;
  line-height: 1.2;
  letter-spacing: 0.5px;
  cursor: pointer;
}
.brand-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: var(--campus-primary, #2f6bff);
  box-shadow: 0 0 0 4px color-mix(in srgb, var(--campus-primary, #2f6bff) 22%, transparent);
}
.aside-portal {
  padding: 0 18px 10px;
  color: var(--shell-aside-muted, var(--text-muted));
  font-size: 12px;
}
.aside-nav {
  flex: 1;
  overflow-y: auto;
  padding: 6px 10px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.aside-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 10px;
  color: var(--shell-aside-text, #41464d);
  font-size: 14px;
  line-height: 1.5;
  opacity: 0.82;
  transition: background 0.15s, opacity 0.15s;
}
.aside-item:hover {
  background: color-mix(in srgb, var(--campus-primary, #2f6bff) 12%, transparent);
  opacity: 1;
}
.aside-item.active {
  background: var(--shell-active-bg, #eef3ff);
  color: #fff;
  box-shadow: inset 3px 0 0 var(--campus-primary, #2f6bff);
  font-weight: 600;
  opacity: 1;
}
.aside-icon {
  width: 18px;
  text-align: center;
}
.aside-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  border-top: 1px solid var(--shell-border, #eef0f3);
}
.user-name {
  font-size: 13px;
  color: var(--shell-aside-muted, #5b6168);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ---------------- 主体 ---------------- */
.shell-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.shell-header {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  /* 允许换行：窗口变窄时导航整体落到第二行，而不是被裁掉划不到 */
  flex-wrap: wrap;
  align-items: center;
  gap: 18px;
  row-gap: 6px;
  min-height: 60px;
  padding: 8px 24px;
  background: var(--shell-header-bg, #fff);
  border-bottom: 1px solid var(--shell-border, #eef0f3);
  box-shadow: 0 2px 10px rgba(17, 24, 39, 0.04);
}
.header-left {
  display: flex;
  align-items: center;
  gap: 14px;
  flex: 0 0 auto;
}
.brand {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 18px;
  font-weight: 700;
  cursor: pointer;
  white-space: nowrap;
}
.brand-tag {
  padding: 2px 8px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--campus-primary, #2f6bff) 12%, #fff);
  color: var(--campus-primary, #2f6bff);
  font-size: 12px;
  font-weight: 600;
}
.location {
  padding: 4px 10px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--campus-primary, #2f6bff) 10%, #fff);
  color: var(--campus-primary, #2f6bff);
  font-size: 13px;
  white-space: nowrap;
}
.crumb {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  color: #6b7280;
  white-space: nowrap;
}
.crumb-portal {
  color: var(--text-muted);
}
.crumb-sep {
  color: #d0d4da;
}
.crumb-page {
  color: #1f2329;
  font-weight: 600;
}
.header-search {
  flex: 1 1 220px;
  min-width: 0;
  max-width: 420px;
  display: flex;
  align-items: center;
  gap: 10px;
}
.header-search :deep(.el-input) {
  min-width: 0;
}
.search-icon {
  filter: grayscale(1);
  opacity: 0.6;
}
.header-nav {
  flex: 2 1 260px;
  min-width: 0;
  display: flex;
  /* 关键：换行而不是横向滚动。横向滚动条是隐藏的，鼠标用户划不到后面的菜单 */
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}
.nav-item {
  flex: 0 0 auto;
  padding: 8px 12px;
  border-radius: 10px;
  color: #41464d;
  font-size: 14px;
  white-space: nowrap;
  transition: background 0.15s, color 0.15s;
}
.nav-item:hover {
  background: color-mix(in srgb, var(--campus-primary, #2f6bff) 10%, #fff);
  color: var(--campus-primary, #2f6bff);
}
.nav-item.active {
  background: var(--campus-primary, #2f6bff);
  color: #fff;
  font-weight: 600;
  box-shadow: 0 4px 12px color-mix(in srgb, var(--campus-primary, #2f6bff) 30%, transparent);
}
.header-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 12px;
  flex: 0 0 auto;
}
.user-chip {
  cursor: pointer;
  color: #41464d;
  font-size: 14px;
  padding: 6px 10px;
  border-radius: 10px;
}
.user-chip:hover {
  background: #f4f6fa;
}
.caret {
  color: #9aa0a6;
  font-size: 12px;
}
.nav-badge {
  display: inline-block;
  min-width: 18px;
  height: 18px;
  margin-left: 6px;
  padding: 0 5px;
  border-radius: 9px;
  background: #ff4d4f;
  color: #fff;
  font-size: 11px;
  line-height: 18px;
  text-align: center;
  vertical-align: middle;
}

.shell-main {
  flex: 1;
  padding: 18px 24px 32px;
  width: 100%;
  max-width: 1200px;
  margin: 0 auto;
}
.shell.has-sidebar .shell-main {
  max-width: none;
}
.shell.is-wide .shell-main {
  max-width: none;
}

/* ---------------- 学生端底部导航 ---------------- */
.tabbar {
  display: none;
}

/* 窄一点的窗口：优先收起顶部搜索框，把宽度让给功能键（搜索入口仍在导航里） */
@media (max-width: 1280px) {
  .header-search {
    display: none;
  }
  /* 手机端横向导航默认隐藏，仅在窄屏显示 */
  .sidebar-mobile-nav {
    display: none;
  }
}

/* 再窄：顶部改成两行，操作区第一行、导航第二行，导航自动换行，绝不会被裁掉
   （原来断点是 1200px，1280~1440 之间导航靠 overflow-x 滑动，滚动条又是隐形的，
   鼠标用户根本划不到「消息/个人中心」，所以把断点提到 1440px） */
@media (max-width: 1440px) {
  .shell-header {
    flex-wrap: wrap;
    height: auto;
    min-height: 60px;
    padding: 8px 16px;
    row-gap: 6px;
  }
  .header-left {
    flex: 1 1 auto;
    min-width: 0;
  }
  .header-actions {
    margin-left: auto;
  }
  .header-nav {
    order: 10;
    flex: 1 1 100%;
    width: 100%;
    min-width: 0;
    flex-wrap: wrap;
    overflow-x: visible;
    row-gap: 4px;
    padding-bottom: 2px;
  }
  .shell-main {
    padding-top: 12px;
  }
}

@media (max-width: 1100px) {
  .location {
    display: none;
  }
  .brand-tag {
    display: none;
  }
}

  @media (max-width: 900px) {
    .shell-aside {
      display: none;
    }
    .header-nav,
    .location {
      display: none;
    }
    .header-nav.sidebar-mobile-nav {
      display: flex;
      order: 10;
      flex: 1 1 100%;
      width: 100%;
      flex-wrap: wrap;
      row-gap: 4px;
      gap: 4px 10px;
      overflow-x: visible;
      padding-bottom: 2px;
    }
  .shell-header {
    padding: 0 14px;
    gap: 10px;
  }
  .shell-main {
    padding: 12px 12px 84px;
  }
  .header-search {
    max-width: none;
  }
  .tabbar {
    position: fixed;
    left: 0;
    right: 0;
    bottom: 0;
    z-index: 30;
    display: flex;
    background: var(--shell-header-bg, #fff);
    border-top: 1px solid var(--shell-border, #eef0f3);
    padding: 6px 0 calc(6px + env(safe-area-inset-bottom));
  }
  .tab-item {
    flex: 1;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 2px;
    color: var(--text-muted);
    font-size: 12px;
  }
  .tab-item.active {
    color: var(--campus-primary, #2f6bff);
    font-weight: 600;
  }
  .tab-icon {
    font-size: 18px;
  }
}
</style>
