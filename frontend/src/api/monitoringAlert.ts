import request from '@/utils/request'
import type { RouterResponse } from '@/types'

/**
 * OSS 告警中心 API（v0.3.0 V0-1）
 *
 * 后端：GET /api/monitoring/alerts
 * 数据源为 SECURITY_ALERT 审计行，列表是「有上限抓取 + 客户端分页」，
 * truncated=true 时前端必须提示缩小时间窗（不是全量告警）。
 */

export interface AlertItem {
  eventId: string
  alertType: string
  title: string | null
  description: string | null
  severity: string
  clientIp: string | null
  threshold: string | null
  timestamp: string
  status: string
  source: string
}

export interface AlertListResponse {
  items: AlertItem[]
  totalElements: number
  scanned: number
  truncated: boolean
  page: number
  size: number
}

export interface AlertQuery {
  startTime?: string
  endTime?: string
  severity?: string
  alertType?: string
  includeHandled?: boolean
  page?: number
  size?: number
}

/** 查询告警列表（page 从 0 开始） */
export const queryAlerts = async (
  params: AlertQuery = {}
): Promise<RouterResponse<AlertListResponse>> => {
  const response = await request.get<RouterResponse<AlertListResponse>>(
    '/monitoring/alerts',
    { params }
  )
  return response.data
}

/** 告警处理状态请求体 */
export interface AlertStateRequest {
  status: 'ACK' | 'MUTED' | 'RESOLVED'
  muteUntil?: string
}

/**
 * 标记告警状态（ACK / MUTED / RESOLVED）。
 * 操作人由服务端从认证主体取，请求体不传 operator。
 */
export const markAlertState = async (
  eventId: string,
  payload: AlertStateRequest
): Promise<RouterResponse<void>> => {
  const response = await request.put<RouterResponse<void>>(
    `/monitoring/alerts/${encodeURIComponent(eventId)}/state`,
    payload
  )
  return response.data
}
