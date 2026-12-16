import { get, post, TOKEN_KEY } from '@/utils/request'

/**
 * AI 接口单独放宽超时。
 *
 * 原因：AI 请求要等大模型生成完才返回，实测「AI 点餐」一次 20 秒左右（提示词里带了菜品清单），
 * 而全局 axios 超时是 20 秒，会出现「后端还在算、前端已经放弃」的假报错
 * （页面上表现为「AI 服务暂时不可用，请稍后再试」）。
 * 后端 LlmClient 自己的超时是 campus.ai.timeout-ms（默认 45 秒，可在管理端「AI 配置」里改），
 * 前端 60 秒要比它更宽松；流式接口另有「两次增量间隔」超时（默认 60 秒），口径不同。
 */
const AI_TIMEOUT = 60000
const aiConfig = { timeout: AI_TIMEOUT }

/** SSE 走 fetch（axios 拿不到增量流），基础路径与 request.ts 保持一致 */
const API_BASE = import.meta.env.VITE_API_BASE_URL || '/api'

export interface AiChatParams {
  sessionId?: string
  message: string
  shopId?: string
  limit?: number
}

export interface AiOrderResult {
  sessionId?: string
  reply: string
  dishes: unknown[]
  conditions?: Record<string, string>
  fallback: boolean
  modelVersion?: string
}

export interface AiChatResult {
  sessionId: string
  answer: string
  needTicket: boolean
  fallback: boolean
  knowledge?: string[]
  modelVersion?: string
}

/** 流式回调：delta 增量文本 / done 收尾数据 / error 错误提示 */
export interface SseHandlers {
  onDelta?: (text: string) => void
  onDone?: (data: Record<string, unknown>) => void
  onError?: (message: string) => void
}

/**
 * 读取后端 SSE 流。
 *
 * 后端事件格式（Spring SseEmitter）：
 *   event: delta
 *   data: {"text":"…"}
 *
 * 这里手写解析而不引第三方库：SSE 协议很小，按空行切块即可。
 */
async function postSse(url: string, payload: unknown, handlers: SseHandlers): Promise<void> {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), AI_TIMEOUT)
  try {
    const token = sessionStorage.getItem(TOKEN_KEY)
    const response = await fetch(`${API_BASE}${url}`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: `Bearer ${token}` } : {})
      },
      body: JSON.stringify(payload),
      signal: controller.signal
    })
    if (!response.ok || !response.body) {
      throw new Error(`HTTP ${response.status}`)
    }

    const reader = response.body.getReader()
    const decoder = new TextDecoder('utf-8')
    let buffer = ''

    while (true) {
      const { done, value } = await reader.read()
      if (done) {
        break
      }
      buffer += decoder.decode(value, { stream: true })

      let boundary = buffer.indexOf('\n\n')
      while (boundary >= 0) {
        const chunk = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        boundary = buffer.indexOf('\n\n')

        const event = /event:\s*(.+)/.exec(chunk)?.[1]?.trim() || 'message'
        const rawData = /data:\s*([\s\S]*)/.exec(chunk)?.[1]?.trim()
        if (!rawData) {
          continue
        }
        let data: Record<string, unknown>
        try {
          data = JSON.parse(rawData) as Record<string, unknown>
        } catch {
          data = { text: rawData }
        }
        if (event === 'delta') {
          handlers.onDelta?.(String(data.text ?? ''))
        } else if (event === 'done') {
          handlers.onDone?.(data)
        } else if (event === 'error') {
          handlers.onError?.(String(data.message ?? 'AI 服务异常'))
        }
      }
    }
  } finally {
    clearTimeout(timer)
  }
}

/** AI 自然语言点餐（普通） */
export function aiOrder(data: AiChatParams) {
  return post<AiOrderResult>('/ai/order', data, aiConfig)
}

/** AI 自然语言点餐（流式）：先推推荐语，done 里带菜品卡片 */
export function streamAiOrder(data: AiChatParams, handlers: SseHandlers) {
  return postSse('/ai/order/stream', data, handlers)
}

/** 语义搜索 */
export function semanticSearch(data: AiChatParams) {
  return post<AiOrderResult>('/ai/search', data, aiConfig)
}

/** 个性化推荐：scene 可选 HOME / AI_ORDER / SEARCH */
export function recommend(scene = 'HOME', limit = 6) {
  return get<Record<string, unknown>>('/ai/recommend', { scene, limit }, aiConfig)
}

/** 饮食分析报告 */
export function dietReport(days = 7) {
  return get<Record<string, unknown>>('/ai/diet-report', { days }, aiConfig)
}

/** 智能客服（普通） */
export function chat(data: AiChatParams) {
  return post<AiChatResult>('/ai/chat', data, aiConfig)
}

/** 智能客服（流式）：边收边显示，done 里带 needTicket / sessionId */
export function streamChat(data: AiChatParams, handlers: SseHandlers) {
  return postSse('/ai/chat/stream', data, handlers)
}

export function clearChatContext(sessionId: string) {
  return post<void>('/ai/chat/clear', null, { params: { sessionId } })
}

/** 商户端 AI 能力 */
export function reviewReport() {
  return get<Record<string, unknown>>('/merchant/ai/review-report', undefined, aiConfig)
}

export function businessReport() {
  return get<Record<string, unknown>>('/merchant/ai/business-report', undefined, aiConfig)
}

export function analyzeReview(reviewId: string) {
  return post<Record<string, unknown>>(`/merchant/ai/reviews/${reviewId}/analyze`, null, aiConfig)
}
