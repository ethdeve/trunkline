/**
 * 平台总览取数层（阶段 1 OSS 全量）。
 *
 * 设计原则：所有「数据源降级」集中在此，页面组件只管渲染。任一源失败只置 null，
 * 互不拖累（fail-soft），绝不因为某个折叠区指标挂掉就让整页白屏。
 *
 * 契约见 dev/平台总览页面实施方案 v1.2 第一章 D1~D9。前端 url 一律不带 '/api'
 * （request baseURL=/api），D6 用 getProviderCatalog() 的 /config/providers/catalog。
 */
import { getTeamUsage, type TeamUsageVO } from '@/api/billing'
import { getServiceStats, getDashboardMetrics } from '@/api/dashboard'
import { getExceptionDashboardData } from '@/api/exception'
import { getProviderCatalog, type ProviderCatalogItem } from '@/api/provider'
import { getQuotaStatus, getQuotaUsage, type QuotaStatus, type QuotaUsageItem } from '@/api/quota'
import { getApiKeys } from '@/api/apiKey'
import request from '@/utils/request'
import type { RouterResponse, ApiKeyVO } from '@/types'
import type { ExceptionDashboardData } from '@/types/exception'

/** D5 GET /api/monitoring/health 的响应（无类型 Map，details 按实际键渲染） */
export interface MonitoringHealth {
  status: 'UP' | 'DOWN' | string
  healthy: boolean
  details: Record<string, unknown>
  issues?: string[]
}

/** D2 GET /api/models/stats 响应（后端返回无类型 Map，前端自建接口断言） */
export interface ServiceStats {
  totalModels: number
  totalInstances: number
  totalServices: number
  modelsByService: Record<string, number>
  instancesByService?: Record<string, number>
  serviceTypes?: string[]
}

/** D4 GET /api/dashboard/metrics 响应（无类型 Map） */
export interface DashboardMetrics {
  jvm?: Record<string, unknown>
  http?: Record<string, unknown>
  security?: Record<string, unknown>
  audit?: Record<string, unknown>
  system?: Record<string, unknown>
  monitoring?: Record<string, unknown>
}

export interface OverviewHeadData {
  cur: TeamUsageVO | null
  prev: TeamUsageVO | null
}

export interface ServiceStatusData {
  stats: ServiceStats | null
  exceptions: ExceptionDashboardData | null
  health: MonitoringHealth | null
  providers: ProviderCatalogItem[] | null
  quotaStatus: QuotaStatus | null
}

/**  ISO-8601 带 T 的时间戳（@DateTimeFormat(ISO.DATE_TIME)，空格分隔会 400） */
function isoLocal(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

/** 本月 / 上月团队用量（dimension=COMPANY，year/month 为数字）。单次失败置 null。 */
export async function fetchOverviewHead(): Promise<OverviewHeadData> {
  const now = new Date()
  const prevDate = new Date(now.getFullYear(), now.getMonth() - 1, 1)
  const [curRes, prevRes] = await Promise.allSettled([
    getTeamUsage({ dimension: 'COMPANY', year: now.getFullYear(), month: now.getMonth() + 1 }),
    getTeamUsage({ dimension: 'COMPANY', year: prevDate.getFullYear(), month: prevDate.getMonth() + 1 })
  ])
  return {
    cur: curRes.status === 'fulfilled' ? (curRes.value.data?.data ?? null) : null,
    prev: prevRes.status === 'fulfilled' ? (prevRes.value.data?.data ?? null) : null
  }
}

/** 六项状态条取数：D2 + D3 + D5 + D6 + D7，每源独立降级。 */
export async function fetchServiceStatus(): Promise<ServiceStatusData> {
  const end = new Date()
  const start = new Date(end.getTime() - 24 * 60 * 60 * 1000)
  const [statsRes, excRes, healthRes, provRes, quotaRes] = await Promise.allSettled([
    getServiceStats(),
    getExceptionDashboardData(isoLocal(start), isoLocal(end)),
    request.get<RouterResponse<MonitoringHealth>>('/monitoring/health'),
    getProviderCatalog(),
    getQuotaStatus()
  ])
  return {
    stats: statsRes.status === 'fulfilled' ? (statsRes.value.data?.data as unknown as ServiceStats ?? null) : null,
    exceptions: excRes.status === 'fulfilled' ? (excRes.value ?? null) : null,
    health: healthRes.status === 'fulfilled' ? (healthRes.value.data?.data ?? null) : null,
    providers: provRes.status === 'fulfilled' ? (provRes.value.data?.data ?? null) : null,
    quotaStatus: quotaRes.status === 'fulfilled' ? (quotaRes.value ?? null) : null
  }
}

/** 技术指标折叠区取数（D4），失败返回 null。 */
export async function fetchDashboardMetrics(): Promise<DashboardMetrics | null> {
  try {
    const res = await getDashboardMetrics()
    return (res.data?.data as unknown as DashboardMetrics) ?? null
  } catch {
    return null
  }
}

/** 密钥列表（D9），失败返回空数组。 */
export async function fetchApiKeys(): Promise<ApiKeyVO[]> {
  try {
    // getApiKeys() 已解包，返回 ApiKeyListVO（不是 AxiosResponse）
    const data = await getApiKeys()
    return data.items ?? []
  } catch {
    return []
  }
}

/** 按密钥查月度额度用量（D8），单次失败返回空数组。 */
export async function fetchKeyUsage(apiKeyId: string): Promise<QuotaUsageItem[]> {
  try {
    return await getQuotaUsage({ apiKeyId, window: 'MONTH' })
  } catch {
    return []
  }
}
