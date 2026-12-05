import { get, post, put } from '@/utils/request'

/** 模型配置视图（Key 只返回掩码） */
export interface AiConfigView {
  provider: string
  apiUrl: string
  model: string
  temperature: number
  maxTokens: number
  timeoutMs: number
  enabled: boolean
  source: string
  apiKeyConfigured: boolean
  apiKeyMasked: string
  updatedAt: string | null
  fallbackEnabled: boolean
}

/** 保存入参：apiKey 留空表示保持原值 */
export interface AiConfigPayload {
  provider?: string
  apiUrl: string
  model: string
  apiKey?: string
  temperature?: number
  maxTokens?: number
  timeoutMs?: number
  enabled?: boolean
}

export interface AiCallRow {
  capability: string
  provider: string
  model: string
  promptTokens: number | null
  completionTokens: number | null
  totalTokens: number | null
  latencyMs: number
  success: number
  errorCode: number | null
  errorMsg: string | null
  createTime: string
}

export interface CapabilityStat {
  capability: string
  calls: number
  failures: number
  avgLatencyMs: number
  promptTokens: number
  completionTokens: number
  lastError: string | null
  lastAt: string | null
}

export interface AiMetrics {
  totalCalls: number
  failures: number
  failureRate: number
  capabilities: CapabilityStat[]
}

export interface AiHealth {
  available: boolean
  modelVersion: string
  config: AiConfigView
  circuit: {
    open: boolean
    consecutiveFailures: number
    remainingMs: number
    failureThreshold: number
    openSeconds: number
  }
  metrics: AiMetrics
}

export interface PromptItem {
  name: string
  chars: number
  version: string
  externalOverride: boolean
}

export function getAiConfig() {
  return get<AiConfigView>('/admin/ai/config')
}

export function saveAiConfig(data: AiConfigPayload) {
  return put<AiConfigView>('/admin/ai/config', data)
}

export function getAiHealth() {
  return get<AiHealth>('/admin/ai/health')
}

export function testAiConnection() {
  return post<Record<string, unknown>>('/admin/ai/test')
}

export function listAiCalls(limit = 50) {
  return get<AiCallRow[]>('/admin/ai/calls', { limit })
}

export function listPrompts() {
  return get<PromptItem[]>('/admin/ai/prompts')
}

export function reloadPrompts() {
  return post<PromptItem[]>('/admin/ai/prompts/reload')
}