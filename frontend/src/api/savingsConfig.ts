import request from '@/utils/request'
import type { RouterResponse } from '@/types'

/**
 * 节降成本配置 API（落地方案 C0.2）
 *
 * 对应后端 SavingsConfigController（/api/config/savings）：
 * - GET  /            查询全部配置项快照（tier/key/value/editable/reason）
 * - PUT  /            热改 A/B 类键；C 类键后端返回 IMMUTABLE_AT_RUNTIME
 *
 * 纯 OSS 部署 A 类仍可热改（kill switch 是安全能力）；B 类需企业版 billing 位。
 */

export type SavingsTier = 'A' | 'B' | 'C'

export interface SavingsConfigItem {
  key: string
  tier: SavingsTier
  value: string
  editable: boolean
  reason: string
}

/** 查询配置快照 */
export const fetchSavingsConfig = async (): Promise<SavingsConfigItem[]> => {
  const response = await request.get<RouterResponse<SavingsConfigItem[]>>('/config/savings')
  return response.data?.data ?? []
}

/** 热改单个配置项 */
export const updateSavingsConfig = async (
  key: string,
  value: string | number | boolean
): Promise<RouterResponse<Record<string, unknown>>> => {
  const response = await request.put<RouterResponse<Record<string, unknown>>>('/config/savings', { key, value })
  return response.data
}
