import axios, { type AxiosProgressEvent, type AxiosResponse } from 'axios'
import SparkMD5 from 'spark-md5'

import { TOKEN_KEY } from '@/utils/request'

/**
 * 文件模块接口。
 *
 * 这里刻意**不复用全局 request.ts 的 axios 实例**：
 * 全局拦截器会把所有非 200 的 code 统一弹 ElMessage，
 * 而分片上传需要自己识别 `code=4001`（分片损坏）并静默重传，
 * 用独立实例才能拿到业务码、避免刷屏。
 */
const BASE = import.meta.env.VITE_API_BASE_URL || '/api'

const http = axios.create({ baseURL: BASE, timeout: 180000 })

// 文件模块使用独立 axios 实例，但仍必须携带当前登录 Token：
// 分片上传、合并、列表、删除接口都受 AuthInterceptor 保护。
http.interceptors.request.use((config) => {
  const token = sessionStorage.getItem(TOKEN_KEY)
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

interface Result<T> {
  code: number
  message: string
  data: T
}

/** 带业务码的错误，前端据此判断是否需要重传该分片 */
export class FileApiError extends Error {
  code: number

  constructor(code: number, message: string) {
    super(message)
    this.code = code
  }
}

async function unwrap<T>(promise: Promise<AxiosResponse<Result<T>>>): Promise<T> {
  const response = await promise
  const body = response.data
  if (body.code !== 200) {
    throw new FileApiError(body.code, body.message || '请求失败')
  }
  return body.data
}

/** 分片 MD5 不一致时后端返回的业务码 */
export const CODE_CHUNK_MD5_MISMATCH = 4001

export interface ChunkInitRequest {
  fileName: string
  fileSize: number
  md5: string
  chunkSize?: number
}

export interface ChunkInitResponse {
  fileId: string
  fileName: string
  fileSize: number
  chunkSize: number
  chunkTotal: number
  /** 已上传分片序号（断点续传依据） */
  uploaded: number[]
  /** true 表示秒传 */
  instant: boolean
  downloadUrl: string
}

export interface FileItem {
  id: string
  fileName: string
  fileSize: number
  md5: string
  chunkTotal: number
  status: number
  downloadUrl: string
  createTime?: string
}

export interface BatchItem {
  fileName: string
  fileSize: number
  success: boolean
  fileId?: string
  downloadUrl?: string
  message?: string
}

export interface PageResult<T> {
  total: number
  pageNum: number
  pageSize: number
  list: T[]
}

/** 1) 初始化：秒传 / 续传 / 新建 */
export function initChunkUpload(data: ChunkInitRequest) {
  return unwrap<ChunkInitResponse>(http.post('/files/init', data))
}

/** 2) 上传单个分片 */
export function uploadChunk(form: FormData, onProgress?: (percent: number) => void) {
  return unwrap<void>(
    http.post('/files/upload/chunk', form, {
      onUploadProgress: (e: AxiosProgressEvent) => {
        if (onProgress && e.total) onProgress(Math.round((e.loaded / e.total) * 100))
      }
    })
  )
}

/** 3) 合并分片 */
export function completeUpload(fileId: string) {
  return unwrap<FileItem>(http.post(`/files/complete?fileId=${encodeURIComponent(fileId)}`))
}

/** 4) 小文件批量上传 */
function batchUploadDirect(files: File[], onProgress?: (percent: number) => void) {
  const form = new FormData()
  files.forEach((file) => form.append('files', file))
  return unwrap<BatchItem[]>(
    http.post('/files/upload/batch', form, {
      onUploadProgress: (e: AxiosProgressEvent) => {
        if (onProgress && e.total) onProgress(Math.round((e.loaded / e.total) * 100))
      }
    })
  )
}

/** 小文件批量上传（保持原有接口行为） */
export function batchUpload(files: File[], onProgress?: (percent: number) => void) {
  return batchUploadDirect(files, onProgress)
}

const SMART_CHUNK_SIZE = 5 * 1024 * 1024

/**
 * 业务通用上传：
 * - <= 5MB 走批量接口，适合聊天图片/评价图片等小文件
 * - > 5MB 自动走分片上传 + 断点续传，避免大图/附件一次上传失败后重头开始
 * 返回结构与 batchUpload 一致，业务调用方无需感知底层是批量还是分片。
 */
async function uploadLargeFile(file: File, onProgress?: (percent: number) => void): Promise<BatchItem> {
  const md5 = SparkMD5.ArrayBuffer.hash(await file.arrayBuffer())
  const init = await initChunkUpload({
    fileName: file.name,
    fileSize: file.size,
    md5,
    chunkSize: SMART_CHUNK_SIZE
  })
  if (init.instant) {
    onProgress?.(100)
    return {
      fileName: init.fileName,
      fileSize: init.fileSize,
      success: true,
      fileId: init.fileId,
      downloadUrl: init.downloadUrl
    }
  }
  const uploaded = new Set(init.uploaded)
  const total = init.chunkTotal
  for (let index = 0; index < total; index++) {
    if (uploaded.has(index)) continue
    const blob = file.slice(index * init.chunkSize, (index + 1) * init.chunkSize)
    const chunkMd5 = SparkMD5.ArrayBuffer.hash(await blob.arrayBuffer())
    let lastError: unknown
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        const form = new FormData()
        form.append('fileId', init.fileId)
        form.append('chunkIndex', String(index))
        form.append('chunkMd5', chunkMd5)
        form.append('file', blob, `${file.name}.part${index}`)
        await uploadChunk(form, (percent) => {
          onProgress?.(Math.round(((index + percent / 100) / total) * 100))
        })
        lastError = undefined
        break
      } catch (error) {
        lastError = error
        const retryable = error instanceof FileApiError && error.code === CODE_CHUNK_MD5_MISMATCH
        if (!retryable) throw error
      }
    }
    if (lastError) throw lastError
  }
  const done = await completeUpload(init.fileId)
  onProgress?.(100)
  return {
    fileName: done.fileName,
    fileSize: done.fileSize,
    success: true,
    fileId: done.id,
    downloadUrl: done.downloadUrl
  }
}

/** 聊天图片、评价图片等业务上传入口：自动选择批量或分片续传 */
export async function smartUpload(files: File[], onProgress?: (percent: number) => void): Promise<BatchItem[]> {
  const results: BatchItem[] = []
  for (const file of files) {
    try {
      if (file.size > SMART_CHUNK_SIZE) {
        results.push(await uploadLargeFile(file, onProgress))
      } else {
        const [item] = await batchUploadDirect([file], onProgress)
        results.push(item ?? {
          fileName: file.name,
          fileSize: file.size,
          success: false,
          message: '上传失败'
        })
      }
    } catch (error) {
      results.push({
        fileName: file.name,
        fileSize: file.size,
        success: false,
        message: error instanceof Error ? error.message : String(error)
      })
    }
  }
  return results
}

/** 5) 文件列表 */
export function listFiles(pageNum = 1, pageSize = 20) {
  return unwrap<PageResult<FileItem>>(http.get('/files', { params: { pageNum, pageSize } }))
}

/** 6) 删除文件 */
export function deleteFile(id: string) {
  return unwrap<void>(http.delete(`/files/${id}`))
}

/** 下载地址（与 axios 实例同源，供 fetch 做 Range 下载用） */
export function fileDownloadUrl(id: string) {
  return `${BASE}/files/${id}/download`
}
