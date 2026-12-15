import { fileURLToPath, URL } from 'node:url'

import vue from '@vitejs/plugin-vue'
import { defineConfig, loadEnv } from 'vite'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

// 开发环境：前端 5173，后端默认 8080（context-path 为 /api）
// 通过代理转发 /api，前端代码里只写相对路径，避免硬编码后端地址。
// 本机 8080 被其他项目占用时，在 frontend/.env.local 写 BACKEND_ORIGIN=http://127.0.0.1:8081 覆盖。
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  const backendOrigin = env.BACKEND_ORIGIN || process.env.BACKEND_ORIGIN || 'http://localhost:8080'
  return {
  // 构建产物静态资源前缀：打包时设置 VITE_CDN_BASE=https://cdn.example.com/，
  // 生成的 JS/CSS 会引用 CDN 地址；开发态或本地默认 '/'，不影响 5173 调试。
  base: process.env.VITE_CDN_BASE || '/',
  plugins: [
    vue(),
    // element-plus 按需自动引入：模板组件与命令式 API 自动导入，对应样式也按需加载
    AutoImport({ resolvers: [ElementPlusResolver()] }),
    Components({ resolvers: [ElementPlusResolver()] })
  ],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  server: {
    port: 5173,
    open: false,
    // 监听所有网卡，便于同一局域网内用 http://<本机IP>:5173 访问演示
    host: true,
    proxy: {
      '/api': {
        target: backendOrigin,
        changeOrigin: true,
        // 允许 WebSocket 升级：订单实时通知走 /api/ws/order
        ws: true,
        /**
         * 用局域网 IP（如 http://10.6.x.x:5173）访问时，浏览器会带
         * Origin: http://10.6.x.x:5173，代理原样转发会被后端 CORS 拒绝（403）。
         * 这里统一改写成后端白名单里的 localhost，开发环境就不再受访问地址影响。
         */
        configure: (proxy) => {
          proxy.on('proxyReq', (proxyReq) => {
            proxyReq.setHeader('origin', 'http://localhost:5173')
          })
          proxy.on('proxyReqWs', (proxyReq) => {
            proxyReq.setHeader('origin', 'http://localhost:5173')
          })
        }
      }
    }
  },
  build: {
    outDir: 'dist',
    sourcemap: false,
    chunkSizeWarningLimit: 1500,
    rollupOptions: {
      output: {
        // 第三方库分包：把大块头拆成独立 chunk，浏览器可并行下载并长期缓存，
        // 避免全部塞进主包导致首屏被一个超大 JS 阻塞。
        manualChunks: (id: string) => {
          if (!id.includes('node_modules')) return undefined
          if (id.includes('echarts') || id.includes('zrender')) return 'echarts'
          // element-plus（含 @element-plus 图标）不强制合并：配合按需引入，
          // 让各路由只加载自己用到的组件，共享部分由 Rollup 自动提取为公共 chunk
          if (id.includes('element-plus')) return undefined
          if (id.includes('vue') || id.includes('pinia')) return 'vue-vendor'
          return 'vendor'
        }
      }
    }
  }
  }
})
