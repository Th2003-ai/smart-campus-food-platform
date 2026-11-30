/**
 * 高德地图 JS API 2.0 动态加载。
 *
 * <p>Key 与安全密钥从 .env.local 读取（VITE_AMAP_JS_KEY / VITE_AMAP_SECURITY_CODE），
 * 不写死在代码里。加载失败时调用方应降级为文字提示。
 */
let loading: Promise<unknown> | null = null

export function loadAMap(): Promise<any> {
  const global = window as any
  if (global.AMap) {
    return Promise.resolve(global.AMap)
  }
  if (loading) {
    return loading as Promise<any>
  }

  const key = import.meta.env.VITE_AMAP_JS_KEY as string | undefined
  const securityCode = import.meta.env.VITE_AMAP_SECURITY_CODE as string | undefined
  if (!key) {
    return Promise.reject(new Error('未配置 VITE_AMAP_JS_KEY'))
  }

  // 2.0 版本需要先声明安全密钥
  global._AMapSecurityConfig = { securityJsCode: securityCode || '' }

  loading = new Promise((resolve, reject) => {
    const script = document.createElement('script')
    script.src = `https://webapi.amap.com/maps?v=2.0&key=${encodeURIComponent(key)}&plugin=AMap.MoveAnimation`
    script.async = true
    script.onload = () => resolve(global.AMap)
    script.onerror = () => reject(new Error('高德地图脚本加载失败'))
    document.head.appendChild(script)
  })

  return loading as Promise<any>
}
