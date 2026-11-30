<template>
  <el-drawer
    v-model="visible"
    title="选择收货地址"
    direction="btt"
    size="68%"
    class="address-drawer"
  >
    <div class="picker">
      <div class="list" v-loading="loading">
        <div
          v-for="item in addresses"
          :key="item.id"
          class="addr"
          :class="{ active: item.id === selectedId }"
          @click="choose(item)"
        >
          <div class="addr-body">
            <div class="line1">
              <b>{{ item.receiver }}</b>
              <span class="phone">{{ item.phone }}</span>
              <el-tag v-if="item.isDefault" size="small" type="success">默认</el-tag>
            </div>
            <div class="line2">{{ joinAddress(item) }}</div>
          </div>
          <div class="ops" @click.stop>
            <el-button link size="small" @click="openForm(item)">编辑</el-button>
            <el-button v-if="!item.isDefault" link size="small" @click="setDefault(item)">
              设默认
            </el-button>
            <el-button link type="danger" size="small" @click="remove(item)">删除</el-button>
          </div>
        </div>
        <el-empty v-if="!loading && !addresses.length" description="还没有收货地址" />
      </div>
      <div class="footer">
        <el-button type="primary" round class="add-btn" @click="openForm()">
          + 新增收货地址
        </el-button>
      </div>
    </div>

    <el-dialog
      v-model="formVisible"
      :title="form.id ? '编辑地址' : '新增地址'"
      width="430px"
      append-to-body
    >
      <el-form :model="form" label-width="76px">
        <el-form-item label="联系人" required>
          <el-input v-model="form.receiver" maxlength="20" placeholder="收货人姓名" />
        </el-form-item>
        <el-form-item label="手机号" required>
          <el-input v-model="form.phone" maxlength="11" placeholder="11 位手机号" />
        </el-form-item>
        <el-form-item label="校区">
          <el-input v-model="form.campusArea" placeholder="如：四川师范大学成龙校区" />
        </el-form-item>
        <el-form-item label="楼栋">
          <el-input v-model="form.building" placeholder="如：东苑 3 栋" />
        </el-form-item>
        <el-form-item label="详细地址" required>
          <el-input v-model="form.detail" placeholder="如：302 室 / 门口 / 楼下" />
        </el-form-item>
        <el-form-item label="设为默认">
          <el-switch v-model="form.isDefault" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import { addAddress, listAddress, removeAddress, type UserAddress } from '@/api/user'
import { joinAddress } from '@/utils/dict'

const props = defineProps<{ selectedId?: string }>()
const visible = defineModel<boolean>({ required: true })
const emit = defineEmits<{
  (e: 'selected', address: UserAddress): void
  (e: 'changed', addresses: UserAddress[]): void
}>()

const loading = ref(false)
const saving = ref(false)
const addresses = ref<UserAddress[]>([])
const formVisible = ref(false)

const emptyForm = (): UserAddress => ({
  receiver: '',
  phone: '',
  campusArea: '四川师范大学成龙校区',
  building: '',
  detail: '',
  isDefault: false
})

const form = reactive<UserAddress>(emptyForm())

const selectedId = computed(() => props.selectedId || '')

async function load() {
  loading.value = true
  try {
    addresses.value = await listAddress()
    emit('changed', addresses.value)
  } catch {
    addresses.value = []
  } finally {
    loading.value = false
  }
}

watch(visible, (open) => {
  if (open) {
    load()
  }
})

function choose(item: UserAddress) {
  emit('selected', item)
  visible.value = false
}

function openForm(item?: UserAddress) {
  Object.assign(form, item ? { ...item } : emptyForm())
  formVisible.value = true
}

async function save() {
  if (!form.receiver.trim()) {
    ElMessage.warning('请填写联系人')
    return
  }
  if (!/^1\d{10}$/.test(form.phone.trim())) {
    ElMessage.warning('请填写正确的 11 位手机号')
    return
  }
  if (!form.detail.trim()) {
    ElMessage.warning('请填写详细地址')
    return
  }
  saving.value = true
  try {
    await addAddress({ ...form, receiver: form.receiver.trim(), phone: form.phone.trim() })
    ElMessage.success(form.id ? '地址已更新' : '地址已添加')
    formVisible.value = false
    await load()
  } catch {
    // 拦截器已提示
  } finally {
    saving.value = false
  }
}

async function setDefault(item: UserAddress) {
  try {
    await addAddress({ ...item, isDefault: true })
    ElMessage.success('已设为默认地址')
    await load()
  } catch {
    // 拦截器已提示
  }
}

async function remove(item: UserAddress) {
  try {
    await ElMessageBox.confirm(`删除「${item.receiver} ${item.phone}」这个地址？`, '删除地址', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await removeAddress(item.id as string)
    ElMessage.success('已删除')
    await load()
  } catch {
    // 拦截器已提示
  }
}
</script>

<style scoped>
.picker {
  display: flex;
  flex-direction: column;
  height: 100%;
  gap: 12px;
}
.list {
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.addr {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 16px;
  border: 1px solid #eef0f3;
  border-radius: 14px;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}
.addr:hover {
  border-color: #dbe4ff;
  background: #f8faff;
}
.addr.active {
  border-color: #2f6bff;
  background: #eef3ff;
}
.addr-body {
  flex: 1;
  min-width: 0;
}
.line1 {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
}
.phone {
  color: #6b7280;
  font-size: 13px;
}
.line2 {
  margin-top: 5px;
  color: #6b7280;
  font-size: 13px;
  line-height: 1.5;
}
.ops {
  display: flex;
  gap: 4px;
  flex-shrink: 0;
}
.footer {
  padding-top: 4px;
}
.add-btn {
  width: 100%;
}
</style>
