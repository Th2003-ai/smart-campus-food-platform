<template>
  <div class="voice">
    <el-card shadow="never">
      <template #header>
        <div class="head">
          <span>语音点餐（实时对话）</span>
          <span class="hint">
            麦克风 → 流式识别 → 千问下单解析 → 语音朗读
          </span>
        </div>
      </template>

      <div class="stage">
        <div :class="['mic', { on: recording }]">
          <el-icon :size="42"><Microphone /></el-icon>
        </div>
        <div class="state">{{ stateText }}</div>

        <div class="actions">
          <el-button v-if="!recording" type="danger" round size="large" @click="start">开始说话</el-button>
          <el-button v-else type="primary" round size="large" @click="finish">说完了，回答我</el-button>
          <el-button round size="large" :disabled="!answer" @click="speakAgain">再读一遍</el-button>
        </div>
      </div>

      <transition name="fade">
        <div v-if="partial || sentence" class="line">
          <span class="tag">我听你说</span>
          <span class="text">{{ partial || sentence }}</span>
        </div>
      </transition>

      <transition name="fade">
        <div v-if="answer" class="line answer">
          <span class="tag">小助手</span>
          <span class="text">{{ answer }}</span>
        </div>
      </transition>

      <div v-if="dishes.length" class="dishes">
        <el-card v-for="d in dishes" :key="d.id" shadow="hover" class="dish">
          <div class="dish-name">{{ d.name }}</div>
          <div class="dish-price">¥{{ d.price }}</div>
          <div class="dish-shop">{{ d.shopName || '' }}</div>
        </el-card>
      </div>

      <el-alert v-if="error" type="error" :closable="false" :title="error" class="mt" />

      <div class="tips">
        提示：麦克风权限要允许；识别模型首次加载约 30 秒；说一句完整的话，例如
        「我要一份红烧牛肉面和一个豆浆」。
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue'
import { Microphone } from '@element-plus/icons-vue'

/** 语音服务地址：默认本机 8010，可用 VITE_VOICE_WS 覆盖 */
const VOICE_WS = import.meta.env.VITE_VOICE_WS || 'ws://localhost:8010/ws/voice'

const recording = ref(false)
const partial = ref('')
const sentence = ref('')
const answer = ref('')
const error = ref('')
const dishes = ref<Array<{ id: string; name: string; price: number; shopName?: string }>>([])

const stateText = computed(() => {
  if (error.value) return '出错了'
  if (recording.value) return '正在听……说完点右边按钮'
  if (answer.value) return '回答完毕，可以继续说'
  return '点「开始说话」，像打电话一样自然地说'
})

let ws: WebSocket | null = null
let stream: MediaStream | null = null
let audioCtx: AudioContext | null = null
let processor: ScriptProcessorNode | null = null
let source: MediaStreamAudioSourceNode | null = null

function token() {
  return sessionStorage.getItem('campus_token') || ''
}

function connect(): Promise<WebSocket> {
  if (ws && ws.readyState === WebSocket.OPEN) return Promise.resolve(ws)
  return new Promise((resolve, reject) => {
    const socket = new WebSocket(`${VOICE_WS}?token=${encodeURIComponent(token())}`)
    socket.binaryType = 'arraybuffer'
    socket.onopen = () => resolve(socket)
    socket.onerror = () => reject(new Error('连不上语音服务，确认 8010 已启动'))
    socket.onmessage = (ev) => {
      const msg = JSON.parse(ev.data)
      if (msg.type === 'partial') {
        // 用户在说话就打断朗读：这就是"打断（barge-in）"
        if (window.speechSynthesis.speaking) window.speechSynthesis.cancel()
        partial.value = msg.text
      } else if (msg.type === 'final') {
        sentence.value = msg.text
        partial.value = ''
        if (!msg.text) error.value = '没听清，再说一遍'
      } else if (msg.type === 'answer') {
        answer.value = msg.text
        dishes.value = msg.dishes || []
        speak(msg.text)
      } else if (msg.type === 'error') {
        error.value = msg.message
      }
    }
    ws = socket
  })
}

async function start() {
  error.value = ''
  answer.value = ''
  dishes.value = []
  partial.value = ''
  sentence.value = ''
  try {
    const socket = await connect()
    stream = await navigator.mediaDevices.getUserMedia({
      audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true }
    })
    audioCtx = new AudioContext({ sampleRate: 16000 })
    source = audioCtx.createMediaStreamSource(stream)
    processor = audioCtx.createScriptProcessor(4096, 1, 1)
    processor.onaudioprocess = (e) => {
      if (!recording.value || socket.readyState !== WebSocket.OPEN) return
      const input = e.inputBuffer.getChannelData(0)
      const pcm = new Int16Array(input.length)
      for (let i = 0; i < input.length; i += 1) {
        const s = Math.max(-1, Math.min(1, input[i]))
        pcm[i] = s < 0 ? s * 0x8000 : s * 0x7fff  /*补码边界。都乘 32768 时 +1.0 会回绕成 −32768（爆音）。*/
      }
      socket.send(pcm.buffer)
    }
    source.connect(processor)
    processor.connect(audioCtx.destination)
    recording.value = true
  } catch (e) {
    error.value = (e as Error).message || '麦克风打开失败'
    stopCapture()
  }
}

function stopCapture() {
  recording.value = false
  processor?.disconnect()
  source?.disconnect()
  processor = null
  source = null
  stream?.getTracks().forEach((t) => t.stop())
  stream = null
  audioCtx?.close()
  audioCtx = null
}

function finish() {
  stopCapture()
  if (ws && ws.readyState === WebSocket.OPEN) {
    ws.send(JSON.stringify({ type: 'end' }))
  }
}

function pickVoice(): SpeechSynthesisVoice | null {
  const voices = window.speechSynthesis?.getVoices() || []
  return voices.find((v) => /zh[-_]CN/i.test(v.lang)) || voices.find((v) => /zh/i.test(v.lang)) || null
}

function speak(text: string) {
  if (!text || !window.speechSynthesis) return
  window.speechSynthesis.cancel()
  const utter = new SpeechSynthesisUtterance(text)
  utter.lang = 'zh-CN'
  utter.rate = 1.05
  const voice = pickVoice()
  if (voice) utter.voice = voice
  window.speechSynthesis.speak(utter)
}

function speakAgain() {
  speak(answer.value)
}

onUnmounted(() => {
  stopCapture()
  window.speechSynthesis?.cancel()
  ws?.close()
})
</script>

<style scoped>
.voice {
  max-width: 860px;
  margin: 0 auto;
}
.head {
  display: flex;
  align-items: baseline;
  gap: 12px;
}
.hint {
  color: #909399;
  font-size: 12px;
}
.stage {
  text-align: center;
  padding: 8px 0 4px;
}
.mic {
  width: 96px;
  height: 96px;
  margin: 0 auto 12px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
  background: #c0392b;
  opacity: 0.85;
  transition: transform 0.2s, box-shadow 0.2s;
}
.mic.on {
  animation: pulse 1.2s infinite;
  background: #e74c3c;
}
@keyframes pulse {
  0% {
    box-shadow: 0 0 0 0 rgba(231, 76, 60, 0.55);
  }
  70% {
    box-shadow: 0 0 0 22px rgba(231, 76, 60, 0);
  }
  100% {
    box-shadow: 0 0 0 0 rgba(231, 76, 60, 0);
  }
}
.state {
  color: #606266;
  margin-bottom: 16px;
}
.actions {
  display: flex;
  gap: 12px;
  justify-content: center;
  margin-bottom: 18px;
}
.line {
  display: flex;
  gap: 10px;
  align-items: flex-start;
  padding: 10px 12px;
  border-radius: 8px;
  background: #f7f8fa;
  margin-bottom: 10px;
}
.line.answer {
  background: #fdf2f0;
}
.tag {
  flex: none;
  font-size: 12px;
  color: #c0392b;
  border: 1px solid #f0c4bc;
  border-radius: 4px;
  padding: 0 6px;
  line-height: 20px;
}
.text {
  line-height: 1.7;
  word-break: break-all;
}
.dishes {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 10px;
  margin: 12px 0;
}
.dish-name {
  font-weight: 600;
}
.dish-price {
  color: #c0392b;
  margin: 4px 0;
}
.dish-shop {
  color: #909399;
  font-size: 12px;
}
.tips {
  margin-top: 14px;
  color: #909399;
  font-size: 12px;
  line-height: 1.7;
}
.mt {
  margin-top: 12px;
}
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s;
}
.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}
</style>