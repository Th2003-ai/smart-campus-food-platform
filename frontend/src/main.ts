import { createApp } from 'vue'
import { createPinia } from 'pinia'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'

// element-plus 改为按需引入：模板组件的样式由 unplugin 自动处理。
// 这里补充命令式 API（ElMessage/MessageBox/Notification/Loading）与基础样式，
// 因为它们是在 JS 里手动 import 调用的，resolver 不会自动注入其样式。
import 'element-plus/theme-chalk/base.css'
import 'element-plus/theme-chalk/el-message.css'
import 'element-plus/theme-chalk/el-message-box.css'
import 'element-plus/theme-chalk/el-notification.css'
import 'element-plus/theme-chalk/el-loading.css'
import '@/styles/index.css'
// 四端配色：按 <html data-portal> 切换，放在最后以覆盖 element-plus 变量
import '@/styles/theme.css'

import App from '@/App.vue'
import router from '@/router'

const app = createApp(App)

// 保留图标全量注册（图标库 gzip 体积很小），模板里可直接 <el-icon><User /></el-icon>
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

app.use(createPinia())
app.use(router)
app.mount('#app')
