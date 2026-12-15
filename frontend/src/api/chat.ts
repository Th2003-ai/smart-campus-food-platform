import { get, post } from '@/utils/request'

/** 一条聊天消息（订单会话 / 客服会话共用） */
export interface ChatMessage {
  id: string
  /** 会话ID：订单ID，或客服会话 SUPPORT:{userId} */
  orderId: string
  fromUserId: string
  fromRole: string
  /** 1 文本 / 2 图片（图片时 content 是文件ID） */
  msgType?: number
  content: string
  createTime: string
  /** 自己发的消息：对方是否已读 */
  readByOther?: boolean
  /** 1 表示已撤回 */
  recalled?: number
}

/** 拉取聊天记录（订单会话仅参与者；客服会话本人或管理员） */
export function listMessages(roomId: string, afterId?: string) {
  return get<ChatMessage[]>(`/chat/${roomId}/messages`, afterId ? { afterId } : undefined)
}

/**
 * 订单沟通会话 ID。
 *
 * <p>目前一个订单只有一个聊天室（学生 / 商户 / 骑手三方可见），
 * 因此直接返回订单 ID；保留 myRole / peerRole 参数，
 * 以后若要拆成「学生↔商户」「学生↔骑手」两个单聊房间只改这里和后端解析。
 */
export function dmThread(orderId: string, _myRole?: string, _peerRole?: string): string {
  return orderId
}

/** 管理端工单：按关联订单打开沟通会话（复用订单聊天室） */
export function serviceThread(orderId: string): string {
  return orderId
}

/** REST 兜底发送（正常走 WebSocket）；msgType=2 时 content 传文件ID */
export function sendMessage(roomId: string, content: string, msgType = 1) {
  return post<ChatMessage>(`/chat/${roomId}/messages`, { content, msgType })
}

/** 当前登录用户的客服会话房间 */
export function mySupportRoom() {
  return get<{ roomId: string; score?: number | null; comment?: string | null }>('/chat/support')
}

/** 管理端：客服会话列表 */
export interface SupportSession {
  roomId: string
  userId: string
  username: string
  nickname?: string
  lastContent: string
  lastTime: string
  /** 当前负责人 */
  assigneeId?: string
  assigneeName?: string
  /** 满意度：1-5 星 */
  score?: number | null
  comment?: string | null
}

export function listSupportRooms() {
  return get<SupportSession[]>('/chat/support/rooms')
}

/** 管理端：订单群聊列表（客服介入入口） */
export interface OrderRoom {
  roomId: string
  orderNo: string
  statusDesc: string
  lastContent: string
  lastTime: string
  /** 客服介入状态：NONE 未申请 / WAITING 待介入 / SERVING 已介入 / CLOSED 已结案 */
  supportState?: 'NONE' | 'WAITING' | 'SERVING' | 'CLOSED'
  /** 已介入的客服昵称 */
  assigneeName?: string | null
}

export function supportOrderRooms() {
  return get<OrderRoom[]>('/chat/support/order-rooms')
}

/** 申请客服介入（订单群聊里的顾客 / 商家 / 骑手） */
export function requestSupport(roomId: string) {
  return post<ChatMessage>(`/chat/${roomId}/support-request`, {})
}

/** 客服介入订单群聊（管理端） */
export function interveneOrderRoom(roomId: string) {
  return post<ChatMessage>(`/chat/support/order-rooms/${roomId}/intervene`, {})
}

/** 未读汇总：total 总数 + rooms 每个会话未读数 */
export interface UnreadSummary {
  total: number
  rooms: Record<string, number>
}

export function unreadSummary() {
  return get<UnreadSummary>('/chat/unread')
}

/** 标记某会话已读 */
export function markRoomRead(roomId: string) {
  return post<void>(`/chat/${roomId}/read`, {})
}

/** 撤回消息（本人、2 分钟内） */
export function recallMessage(roomId: string, messageId: string) {
  return post<ChatMessage>(`/chat/${roomId}/messages/${messageId}/recall`, {})
}

/** 转接客服会话（管理员） */
export function transferSupport(roomId: string, toUserId: string) {
  return post<ChatMessage>(`/chat/support/${roomId}/transfer`, { toUserId })
}

/** 满意度评价（客服会话所属用户） */
export function rateSupport(roomId: string, score: number, comment?: string) {
  return post<void>(`/chat/support/${roomId}/rate`, { score: String(score), comment: comment || '' })
}


/** 一个群聊（roomId = GRP:群ID） */
export interface ChatGroup {
  roomId: string
  name: string
  ownerId?: string
  memberCount?: number
  lastContent?: string
  lastTime?: string | null
  unread?: number
}

/** 我的群聊列表 */
export function myGroups() {
  return get<ChatGroup[]>('/chat/groups')
}

/** 建群候选人 */
export function groupCandidates(keyword?: string) {
  return get<Array<{ userId: string; username: string; nickname?: string; role: string }>>(
    '/chat/groups/candidates',
    keyword ? { keyword } : undefined
  )
}

/** 建群：创建者自动入群 */
export function createGroup(name: string, memberIds: string[]) {
  return post<{ roomId: string; name: string }>('/chat/groups', { name, memberIds })
}

/** 群详情（含成员） */
export function groupDetail(roomId: string) {
  return get<{ roomId: string; name: string; ownerId: string; members: Array<{ userId: string; name: string; role: string }> }>(
    `/chat/groups/${roomId}`
  )
}

/** 拉人进群 */
export function addGroupMembers(roomId: string, userIds: string[]) {
  return post<void>(`/chat/groups/${roomId}/members`, { userIds })
}

/** 退群 */
export function leaveGroup(roomId: string) {
  return post<void>(`/chat/groups/${roomId}/leave`)
}
