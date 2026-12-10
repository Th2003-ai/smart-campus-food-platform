import { post } from '@/utils/request'

/**
 * 菜品图像识别相关接口。
 *
 * 后端：POST /ai/dish/recognize（multipart，字段 file）
 * 返回 top-K 候选 + 与食堂在售菜品的联动结果。
 */

/** 单个候选菜品 */
export interface DishPrediction {
  index: number
  code: string
  name: string
  /** softmax 概率 0~1 */
  probability: number
}

/** 识别联动到的食堂菜品 */
export interface DishMatch {
  dishId: string
  dishName: string
  price: number
  image?: string
  shopId: string
  categoryId?: string
  description?: string
  tags?: string
  cfnClass?: string
  className?: string
  stock: number
  status: number
  monthlySales?: number
  score?: number
  /** 上架且有余量才能下单 */
  orderable: boolean
  classProbability?: number
}

/** 识别结果与食堂在售菜品的联动 */
export interface DishLinkage {
  recognizedName: string
  recognizedCode: string
  matched: boolean
  orderable: boolean
  /** 四种情况各不相同的提示语，直接展示即可 */
  message: string
  dishes: DishMatch[]
  alternatives: DishMatch[]
  recognizableDishCount: number
}

export interface DishRecognitionResult {
  best: DishPrediction
  candidates: DishPrediction[]
  lowConfidence: boolean
  threshold: number
  imageWidth: number
  imageHeight: number
  elapsedMs: number
  tta: boolean
  modelVersion: string
  tip: string
  /** 与食堂菜品的联动；识别本身不依赖数据库，菜品库异常时该字段仍会返回 */
  linkage?: DishLinkage
}

/**
 * 单菜品图片识别：上传一张只含一道菜的照片，返回 top-K 候选与可下单菜品。
 * 多菜同框会输出单一错误结果，页面文案已引导用户对准单个菜拍摄。
 */
export function recognizeDish(file: File, topK = 5, shopId?: string) {
  const form = new FormData()
  form.append('file', file)
  // 不要手动设置 Content-Type，浏览器会自动补 multipart boundary
  return post<DishRecognitionResult>('/ai/dish/recognize', form, {
    params: shopId ? { topK, shopId } : { topK },
    timeout: 60000
  })
}
