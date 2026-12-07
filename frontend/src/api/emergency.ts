import request from '@/utils/request'
import type { RouterResponse } from '@/types'

/**
 * 应急操作 API（P15）
 *
 * 对应后端 MonitoringController（/api/monitoring）：
 * - GET  /emergency/preview?action=  只读影响面预览（二次确认用）
 * - POST /errors/reset               重置错误状态
 * - POST /degradation/force-recovery 强制恢复
 * - POST /cache/clear                清空指标缓存
 * - POST /circuit-breaker/force-open|force-close  强制开/关指标熔断
 *
 * 注意：/actuator/metrics/** 是运维 break-glass 旁路，不写审计，控制台不消费。
 */

export type EmergencyAction =
  | 'clear-cache'
  | 'reset-errors'
  | 'force-recovery'
  | 'breaker-open'
  | 'breaker-close'

export interface EmergencyPreview {
  action: EmergencyAction
  impact: Record<string, unknown>
}

/** 只读预览：任何动作都必须先拿到影响面再弹二次确认 */
export const previewEmergencyAction = async (
  action: EmergencyAction
): Promise<RouterResponse<EmergencyPreview>> => {
  const response = await request.get<RouterResponse<EmergencyPreview>>(
    '/monitoring/emergency/preview',
    { params: { action } }
  )
  return response.data
}

/** 执行已确认的应急动作 */
export const executeEmergencyAction = async (
  action: EmergencyAction,
  payload?: Record<string, string>
): Promise<RouterResponse<unknown>> => {
  const paths: Record<EmergencyAction, string> = {
    'clear-cache': '/monitoring/cache/clear',
    'reset-errors': '/monitoring/errors/reset',
    'force-recovery': '/monitoring/degradation/force-recovery',
    'breaker-open': '/monitoring/circuit-breaker/force-open',
    'breaker-close': '/monitoring/circuit-breaker/force-close'
  }
  const response = await request.post<RouterResponse<unknown>>(paths[action], payload ?? {})
  return response.data
}
