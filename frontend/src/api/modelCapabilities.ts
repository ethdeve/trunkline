import request from '@/utils/request'
import type { RouterResponse } from '@/types'

// v2.1: 模型能力档案（DB 全量画像库，动态更新）
export interface CapabilityStrengths {
  code: string
  chinese: string
  math: string
  reasoning: string
}

export interface ModelCapabilityProfile {
  canonicalId: string
  modelId: string
  vendor: string
  aliases: string[]
  serviceType: string
  functionCall: string
  contextWindow: string
  multimodal: string
  streaming: boolean
  strengths: CapabilityStrengths
  cost: string
  latency: string
  useCases: string[]
  source: string
  reason?: string
  version?: number
  enabled?: boolean
  updatedAt?: string
  description?: string
}

export interface CapabilityFacets {
  vendors: string[]
  useCases: string[]
  provider: string
}

export interface CapabilityFilter {
  useCase?: string
  serviceType?: string
  vendor?: string
  preferStrength?: string
  minLatency?: string
}

export const getCapabilityList = (filter: CapabilityFilter = {}) => {
  return request.get<RouterResponse<ModelCapabilityProfile[]>>('/config/model-capabilities/list', { params: filter })
}

// v2.1：管理端列表（ProfileAdminView，含 version/enabled/reason）
export const getAdminProfiles = () => {
  return request.get<RouterResponse<ModelCapabilityProfile[]>>('/config/model-capabilities/profiles')
}

// v2.1：重新载入（清缓存重读 DB）
export const refreshProfiles = () => {
  return request.post<RouterResponse<Record<string, unknown>>>('/config/model-capabilities/refresh')
}

export const getCapabilityFacets = () => {
  return request.get<RouterResponse<CapabilityFacets>>('/config/model-capabilities/facets')
}

export const getCapability = (modelId: string) => {
  return request.get<RouterResponse<ModelCapabilityProfile>>(`/config/model-capabilities/${encodeURIComponent(modelId)}`)
}
