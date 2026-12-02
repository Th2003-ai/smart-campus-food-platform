<template>
  <!-- 按需引入后，用 ConfigProvider 统一注入中文语言包，替代原来 app.use(ElementPlus, { locale }) -->
  <el-config-provider :locale="zhCn">
    <router-view />
  </el-config-provider>
</template>

<script setup lang="ts">
// 根组件：承载语言包与路由出口，四端布局分别在 src/layouts 下实现
import zhCn from 'element-plus/es/locale/lang/zh-cn'
</script>
