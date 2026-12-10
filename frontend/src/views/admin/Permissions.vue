<template>
  <div class="page perm-page">
    <el-card shadow="never">
      <template #header>
        <div class="card-header">
          <span class="title">角色权限矩阵（四个主体）</span>
          <el-button type="primary" size="small" :loading="saving" @click="saveRole">保存该角色授权</el-button>
        </div>
      </template>

      <el-alert type="info" :closable="false" class="tip"
        title="左侧切换主体，勾选该主体拥有的权限码，并设定数据范围（ALL 全部 / SHOP 本店 / SELF 本人）。保存后立即写回 sys_role_permission，并清掉该角色的权限缓存，下一次请求就按新授权校验。" />

      <el-radio-group v-model="currentRole" class="role-switch" @change="loadRoleRows">
        <el-radio-button v-for="r in roles" :key="r" :label="r">{{ roleText(r) }}</el-radio-button>
      </el-radio-group>

      <el-table :data="permRows" border size="small" stripe v-loading="loading">
        <el-table-column prop="module" label="模块" width="110" />
        <el-table-column prop="permission" label="权限码" min-width="170">
          <template #default="{ row }"><code class="code">{{ row.permission }}</code></template>
        </el-table-column>
        <el-table-column prop="desc" label="含义" min-width="200" />
        <el-table-column label="授权" width="90" align="center">
          <template #default="{ row }">
            <el-switch v-model="row.checked" :disabled="currentRole === 'ADMIN'" />
          </template>
        </el-table-column>
        <el-table-column label="数据范围" width="150">
          <template #default="{ row }">
            <el-select v-model="row.dataScope" size="small" :disabled="!row.checked">
              <el-option v-for="s in scopes" :key="s" :label="s" :value="s" />
            </el-select>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="user-card">
      <template #header>
        <div class="card-header">
          <span class="title">成员管理（sys_user）</span>
          <el-button type="primary" size="small" @click="openCreate">新增成员</el-button>
        </div>
      </template>
      <el-table :data="users" border size="small" stripe v-loading="userLoading">
        <el-table-column prop="username" label="账号" width="140" />
        <el-table-column prop="nickname" label="昵称" min-width="140" />
        <el-table-column prop="phone" label="手机号" width="140" />
        <el-table-column label="角色（可多选）" width="240">
          <template #default="{ row }">
            <el-select
              v-model="row.roles"
              multiple
              collapse-tags
              size="small"
              placeholder="至少一个角色"
              @change="(v: string[]) => changeRoles(row, v)"
            >
              <el-option v-for="r in roles" :key="r" :label="roleText(r)" :value="r" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="row.status === 0 ? 'info' : 'success'" size="small">
              {{ row.status === 0 ? '已停用' : '正常' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="lastLoginTime" label="最近登录" min-width="170" />
        <el-table-column label="操作" width="340" align="center">
          <template #default="{ row }">
            <el-button link type="success" size="small" @click="openUserPerm(row)">个人权限</el-button>
            <el-button link type="primary" size="small" @click="toggleStatus(row)">
              {{ row.status === 0 ? '启用' : '停用' }}
            </el-button>
            <el-button link type="warning" size="small" @click="openReset(row)">重置密码</el-button>
            <el-button link type="danger" size="small" @click="onDeleteUser(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="hint">
        角色可多选（可跨端），<b>第一个为主角色</b>，决定登录后先进入哪个端；账号有多个角色时，
        顶部会出现「切换身份」。权限取所有角色的并集。停用角色不可分配。
        新增成员默认密码 <code class="code">Campus@2026</code>。
      </div>
    </el-card>

    <!-- 个人权限（仿禅道：角色授权 + 个人覆盖，DENY 优先） -->
    <el-dialog
      v-model="userPermVisible"
      :title="`个人权限 - ${userPermUser?.username || ''}`"
      width="680px"
    >
      <div class="user-perm-head">
        <span>角色：<b>{{ userPermUser?.roleName }}</b></span>
        <span class="perm-tip">
          「禁用」优先于角色授权，只影响此账号；「允许」可额外授予角色没有的权限。
        </span>
      </div>
      <el-table
        :data="userPermRows"
        size="small"
        border
        max-height="420"
        v-loading="userPermLoading"
      >
        <el-table-column prop="code" label="权限码" width="190" />
        <el-table-column label="角色授权" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="row.roleHas ? 'success' : 'info'" size="small">
              {{ row.roleHas ? '有' : '无' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="个人设置" align="center">
          <template #default="{ row }">
            <el-radio-group v-model="row.state" size="small">
              <el-radio-button label="ROLE">跟随角色</el-radio-button>
              <el-radio-button label="ALLOW">允许</el-radio-button>
              <el-radio-button label="DENY">禁用</el-radio-button>
            </el-radio-group>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="userPermVisible = false">取消</el-button>
        <el-button type="primary" :loading="userPermSaving" @click="saveUserPerm">
          保存个人权限
        </el-button>
      </template>
    </el-dialog>

    <!-- 新增成员 -->
    <el-dialog v-model="createVisible" title="新增成员" width="420px">
      <el-form :model="createForm" label-width="80px">
        <el-form-item label="账号" required>
          <el-input v-model="createForm.username" placeholder="学号 / 手机号" />
        </el-form-item>
        <el-form-item label="昵称">
          <el-input v-model="createForm.nickname" placeholder="不填则自动生成" />
        </el-form-item>
        <el-form-item label="手机号">
          <el-input v-model="createForm.phone" placeholder="不填则同账号" />
        </el-form-item>
        <el-form-item label="主体" required>
          <el-select v-model="createForm.role" style="width: 100%">
            <el-option v-for="r in roles" :key="r" :label="roleText(r)" :value="r" />
          </el-select>
        </el-form-item>
        <el-form-item label="初始密码">
          <el-input v-model="createForm.password" placeholder="留空使用 Campus@2026" show-password />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitCreate">确定</el-button>
      </template>
    </el-dialog>

    <!-- 重置密码 -->
    <el-dialog v-model="resetVisible" title="重置密码" width="380px">
      <el-form label-width="80px">
        <el-form-item label="账号">
          <el-input :model-value="resetTarget?.username" disabled />
        </el-form-item>
        <el-form-item label="新密码" required>
          <el-input v-model="resetPassword" placeholder="至少 6 位" show-password />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="resetVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitReset">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createPermUser,
  deletePermUser,
  permMatrix,
  permUsers,
  resetUserPassword,
  saveRolePerms,
  saveUserPerms,
  updateUserRole,
  updateUserRoles,
  updateUserStatus,
  userPermMatrix,
  type CreateUserParams,
  type PermMatrix,
  type RolePermItem,
  type SysUserRow,
  type UserPermState
} from '@/api/permission'

/** 权限码 → 中文说明（未列出的按权限码原样展示） */
const PERM_DESC: Record<string, string> = {
  'shop:read': '查看店铺与菜品',
  'order:write': '下单、取消订单',
  'order:read': '查看订单',
  'review:write': '提交评价',
  'ai:use': '使用 AI 点餐/客服',
  'dish:write': '菜品增删改、上下架',
  'dish:read': '查看本店菜品',
  'order:transit': '接单、出餐',
  'review:reply': '回复评价',
  'ai:business': 'AI 经营助手',
  'rider:hall': '查看抢单大厅',
  'rider:grab': '抢单',
  'delivery:transit': '取餐、送达',
  'admin:all': '管理端全部权限'
}

/**
 * 角色中文名的兜底表。
 *
 * <p>角色已经数据化（sys_role），真实名称从 matrix.roleMeta 来；
 * 这里只在内置四端角色上做兜底，新增角色不需要改这里。
 */
const ROLE_TEXT: Record<string, string> = {
  STUDENT: '学生',
  MERCHANT: '商户',
  RIDER: '骑手',
  ADMIN: '管理员'
}

/** 后端下发的角色名称映射（code -> name） */
const roleNameMap = ref<Record<string, string>>({})

interface PermRow {
  permission: string
  module: string
  desc: string
  checked: boolean
  dataScope: string
}

const matrix = ref<PermMatrix>({ roles: [], scopes: [], perms: [], granted: {} })
const roles = ref<string[]>([])
const scopes = ref<string[]>([])
const currentRole = ref('STUDENT')
const permRows = ref<PermRow[]>([])
const users = ref<SysUserRow[]>([])
const loading = ref(false)
const userLoading = ref(false)
const saving = ref(false)
const submitting = ref(false)

const createVisible = ref(false)
const createForm = reactive<CreateUserParams>({
  username: '',
  nickname: '',
  phone: '',
  role: 'STUDENT',
  password: ''
})

const resetVisible = ref(false)
const resetTarget = ref<SysUserRow | null>(null)
const resetPassword = ref('')

/* ---------------- 个人权限（角色 + 个人覆盖） ---------------- */
interface UserPermRowState {
  code: string
  state: UserPermState
  roleHas: boolean
}

const userPermVisible = ref(false)
const userPermLoading = ref(false)
const userPermSaving = ref(false)
const userPermUser = ref<{ id: string; username: string; role: string; roleName: string } | null>(null)
const userPermRows = ref<UserPermRowState[]>([])

/** 打开某个成员的个人权限矩阵 */
async function openUserPerm(row: SysUserRow) {
  userPermVisible.value = true
  userPermLoading.value = true
  userPermUser.value = null
  userPermRows.value = []
  try {
    const res = await userPermMatrix(row.id)
    userPermUser.value = {
      id: res.user.id,
      username: res.user.username,
      role: res.user.role,
      roleName: res.user.roleName
    }
    userPermRows.value = res.perms.map((p) => ({
      code: p.code,
      // NONE：角色没有、个人也没覆盖，等价于“跟随角色”
      state: (p.state === 'NONE' ? 'ROLE' : p.state) as UserPermState,
      roleHas: !!p.roleHas
    }))
  } catch {
    // 拦截器已提示
  } finally {
    userPermLoading.value = false
  }
}

/** 保存个人权限：只提交非“跟随角色”的覆盖项 */
async function saveUserPerm() {
  if (!userPermUser.value) {
    return
  }
  const items = userPermRows.value
    .filter((r) => r.state !== 'ROLE')
    .map((r) => ({ permission: r.code, effect: r.state }))
  userPermSaving.value = true
  try {
    await saveUserPerms(userPermUser.value.id, items)
    ElMessage.success(
      `已保存 ${userPermUser.value.username} 的个人权限（${items.length} 项覆盖）`
    )
    userPermVisible.value = false
  } catch {
    // 拦截器已提示
  } finally {
    userPermSaving.value = false
  }
}

function roleText(role: string) {
  // 优先用 sys_role 里的名称（新增角色自动生效），再回退到内置兜底表
  return roleNameMap.value[role] ?? ROLE_TEXT[role] ?? role
}

/** 用矩阵数据重建当前角色的可编辑行 */
function loadRoleRows() {
  const granted = matrix.value.granted[currentRole.value] ?? {}
  permRows.value = matrix.value.perms.map((perm) => ({
    permission: perm,
    module: perm.split(':')[0],
    desc: PERM_DESC[perm] ?? '',
    checked: perm in granted,
    dataScope: granted[perm] ?? 'SELF'
  }))
}

async function loadMatrix() {
  loading.value = true
  try {
    const data = await permMatrix()
    matrix.value = data
    roles.value = data.roles
    roleNameMap.value = Object.fromEntries(
      (data.roleMeta ?? []).map((item) => [item.code, item.name])
    )
    scopes.value = data.scopes
    if (!roles.value.includes(currentRole.value)) {
      currentRole.value = roles.value[0] ?? 'STUDENT'
    }
    loadRoleRows()
  } finally {
    loading.value = false
  }
}

async function loadUsers() {
  userLoading.value = true
  try {
    const list = await permUsers()
    // 兼容旧后端：没有 roles 时用主角色兜底
    list.forEach((user) => {
      if (!user.roles || !user.roles.length) {
        user.roles = user.role ? [user.role] : []
      }
    })
    users.value = list
  } finally {
    userLoading.value = false
  }
}

async function saveRole() {
  const items: RolePermItem[] = permRows.value
    .filter((r) => r.checked)
    .map((r) => ({ permission: r.permission, dataScope: r.dataScope }))
  saving.value = true
  try {
    await saveRolePerms(currentRole.value, items)
    ElMessage.success(`${roleText(currentRole.value)} 授权已保存（${items.length} 项）`)
    await loadMatrix()
  } finally {
    saving.value = false
  }
}

async function changeRoles(row: SysUserRow, roles: string[]) {
  if (!roles || !roles.length) {
    ElMessage.warning('至少保留一个角色')
    await loadUsers()
    return
  }
  try {
    await updateUserRoles(row.id, roles)
    ElMessage.success(
      `${row.username} 的角色已更新：${roles.map((r) => roleText(r)).join('、')}`
    )
    await loadUsers()
  } catch {
    await loadUsers()
  }
}

async function toggleStatus(row: SysUserRow) {
  const next = row.status === 0 ? 1 : 0
  await updateUserStatus(row.id, next)
  ElMessage.success(`${row.username} 已${next === 1 ? '启用' : '停用'}`)
  await loadUsers()
}

/**
 * 删除成员（逻辑删除）。
 *
 * <p>删除后该角色下的用户数会减少，角色才能被删除；
 * 后端会拒绝「删除自己」和「删除最后一个启用的管理员」。
 */
async function onDeleteUser(row: SysUserRow) {
  try {
    await ElMessageBox.confirm(
      `确定删除成员「${row.username}（${roleText(row.role)}）」？删除后该账号无法登录。`,
      '删除成员',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await deletePermUser(row.id)
    ElMessage.success(`已删除 ${row.username}`)
    await loadUsers()
  } catch {
    // 拦截器已提示（不能删自己 / 最后一个管理员）
  }
}

function openCreate() {
  createForm.username = ''
  createForm.nickname = ''
  createForm.phone = ''
  createForm.role = 'STUDENT'
  createForm.password = ''
  createVisible.value = true
}

async function submitCreate() {
  if (!createForm.username.trim()) {
    ElMessage.warning('账号不能为空')
    return
  }
  submitting.value = true
  try {
    const created = await createPermUser({ ...createForm })
    if (created.defaultPassword) {
      ElMessageBox.alert(
        `账号 ${created.username} 初始密码为 ${created.defaultPassword}，请提醒对方首次登录后修改。`,
        '新增成功',
        { confirmButtonText: '知道了' }
      )
    } else {
      ElMessage.success(`已新增成员 ${created.username}`)
    }
    createVisible.value = false
    await loadUsers()
  } finally {
    submitting.value = false
  }
}

function openReset(row: SysUserRow) {
  resetTarget.value = row
  resetPassword.value = ''
  resetVisible.value = true
}

async function submitReset() {
  if (!resetTarget.value) return
  if (resetPassword.value.length < 6) {
    ElMessage.warning('密码至少 6 位')
    return
  }
  submitting.value = true
  try {
    await resetUserPassword(resetTarget.value.id, resetPassword.value)
    ElMessage.success(`${resetTarget.value.username} 的密码已重置`)
    resetVisible.value = false
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  await Promise.all([loadMatrix(), loadUsers()])
})
</script>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.title {
  font-weight: 600;
}
.tip {
  margin-bottom: 12px;
}
.role-switch {
  margin-bottom: 14px;
}
.code {
  color: #e6a23c;
  background: #fdf6ec;
  border-radius: 4px;
  padding: 0 6px;
  font-size: 12px;
}
.user-card {
  margin-top: 16px;
}
.hint {
  margin-top: 10px;
  font-size: 12px;
  color: #909399;
}
.user-perm-head {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  font-size: 13px;
  color: #4b5563;
}
.perm-tip {
  color: #909399;
  font-size: 12px;
}
</style>
