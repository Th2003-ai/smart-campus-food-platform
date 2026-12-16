<template>
  <div class="delivery-map" :style="{ height }">
    <div ref="mapRef" class="map"></div>

    <div v-if="error" class="fallback">
      <div class="fallback-title">地图暂不可用</div>
      <div class="fallback-text">{{ error }}</div>
      <div v-if="track" class="fallback-meta">
        商家：{{ track.shop.name }}<br />
        收货：{{ track.customer.address || track.customer.name }}<br />
        距离约 {{ track.distanceKm }} km，预计 {{ track.etaMinutes }} 分钟
      </div>
    </div>

    <div v-else class="hud">
      <div class="hud-main">
        <span class="eta">{{ track?.etaMinutes ?? '--' }}<small>分钟</small></span>
        <span class="dist">
          剩余
          {{ track ? (track.remainingKm ?? track.distanceKm * (1 - track.progress)).toFixed(1) : '--' }} km
        </span>
      </div>
      <div class="hud-sub">
        {{
          (track?.orderStatus ?? 0) >= 4
            ? '订单已送达'
            : track?.stage === 'PICKUP'
              ? '骑手正赶往商家'
              : track?.rider?.online
              ? '骑手实时位置'
              : '按配送进度模拟'
        }}
      </div>
    </div>

    <div v-if="routeError" class="route-error">{{ routeError }}</div>
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'

import { getTrack, type DeliveryTrack } from '@/api/delivery'
import { loadAMap } from '@/utils/amap'

const props = withDefaults(defineProps<{ orderId: string; height?: string }>(), {
  height: '340px'
})

const mapRef = ref<HTMLDivElement | null>(null)
const track = ref<DeliveryTrack | null>(null)
const error = ref('')
const routeError = ref('')

let AMap: any = null
let map: any = null
let riderMarker: any = null
let routeLine: any = null
let routePath: any[] = []
let timer: ReturnType<typeof setInterval> | null = null

function lngLat(p: { lng: number; lat: number }) {
  return new AMap.LngLat(p.lng, p.lat)
}

async function refresh() {
  try {
    const data = await getTrack(props.orderId)
    track.value = data
    if (map && riderMarker) {
      riderMarker.setPosition(new AMap.LngLat(data.rider.lng, data.rider.lat))
      // 路线可能晚于地图初始化才有（后端首次规划/缓存刚生成），这里自动补画
      if (!routePath.length && data.polyline?.length) {
        drawRoute()
      }
    }
  } catch {
    if (!track.value) {
      error.value = '轨迹获取失败，请确认订单已分配骑手'
    }
  }
}

function addMarkers() {
  if (!track.value) {
    return
  }
  const shop = new AMap.Marker({
    position: lngLat(track.value.shop),
    offset: new AMap.Pixel(-16, -16),
    content: '<div class="map-pin shop">商</div>'
  })
  const customer = new AMap.Marker({
    position: lngLat(track.value.customer),
    offset: new AMap.Pixel(-16, -16),
    content: '<div class="map-pin customer">客</div>'
  })
  riderMarker = new AMap.Marker({
    position: lngLat(track.value.rider),
    offset: new AMap.Pixel(-18, -18),
    content: '<div class="map-pin rider">🛵</div>',
    zIndex: 130
  })
  map.add([shop, customer, riderMarker])
}

function drawRoute() {
  if (!track.value) {
    return
  }
  const line = track.value.polyline
  if (!line || !line.length) {
    if (!routePath.length) {
      routeError.value = '路线规划失败，请稍后重试'
    }
    return
  }
  if (routePath.length === line.length) {
    return
  }
  routeError.value = ''
  if (routeLine) {
    map.remove(routeLine)
    routeLine = null
  }
  routePath = line.map(([lng, lat]) => new AMap.LngLat(lng, lat))
  addPolyline()
}

function addPolyline() {
  if (!routePath.length) {
    return
  }
  routeLine = new AMap.Polyline({
    path: routePath,
    strokeColor: '#2f6bff',
    strokeWeight: 6,
    strokeOpacity: 0.85,
    lineJoin: 'round',
    showDir: true
  })
  map.add(routeLine)
}

async function init() {
  await refresh()
  try {
    AMap = await loadAMap()
  } catch (e) {
    error.value = (e as Error).message || '地图加载失败'
    return
  }
  if (!mapRef.value || error.value) {
    return
  }
  map = new AMap.Map(mapRef.value, {
    zoom: 16,
    // 以商家位置为中心（成龙校区真实食堂）
    center: [track.value?.shop.lng ?? 104.2016, track.value?.shop.lat ?? 30.565176],
    viewMode: '2D',
    resizeEnable: true
  })
  addMarkers()
  drawRoute()
  // 让商家与顾客同时落在视野内
  map.setFitView(undefined, false, [60, 60, 60, 60])
  timer = setInterval(refresh, 5000)
}

onMounted(init)

onBeforeUnmount(() => {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
  map?.destroy()
  map = null
})
</script>

<style scoped>
.delivery-map {
  position: relative;
  width: 100%;
  border-radius: 14px;
  overflow: hidden;
  background: #eef2f7;
}
.map {
  width: 100%;
  height: 100%;
}
.hud {
  position: absolute;
  left: 14px;
  top: 14px;
  background: rgba(255, 255, 255, 0.95);
  border-radius: 12px;
  padding: 10px 14px;
  box-shadow: 0 6px 18px rgba(31, 35, 41, 0.12);
}
.hud-main {
  display: flex;
  align-items: baseline;
  gap: 10px;
}
.eta {
  font-size: 24px;
  font-weight: 700;
  color: #2f6bff;
}
.eta small {
  font-size: 12px;
  font-weight: 500;
  margin-left: 2px;
}
.dist {
  font-size: 12px;
  color: #6b7280;
}
.hud-sub {
  margin-top: 3px;
  font-size: 12px;
  color: var(--text-muted);
}
.route-error {
  position: absolute;
  left: 14px;
  bottom: 14px;
  padding: 7px 12px;
  border-radius: 10px;
  background: rgba(255, 77, 79, 0.92);
  color: #fff;
  font-size: 12px;
}
.fallback {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  background: #f7f8fa;
  color: #6b7280;
  text-align: center;
  padding: 20px;
}
.fallback-title {
  font-weight: 700;
  color: #1f2329;
}
.fallback-text {
  font-size: 12px;
  color: #9aa0a6;
}
.fallback-meta {
  margin-top: 6px;
  font-size: 13px;
  line-height: 1.7;
}
</style>

<style>
/* 高德 marker 内容由字符串注入，不能用 scoped */
.map-pin {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 13px;
  font-weight: 700;
  color: #fff;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.25);
}
.map-pin.shop {
  background: #ff7a1a;
}
.map-pin.customer {
  background: #10b981;
}
.map-pin.rider {
  background: #fff;
  font-size: 18px;
  border: 2px solid #2f6bff;
}
</style>
