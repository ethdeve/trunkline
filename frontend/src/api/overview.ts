/**
 * 平台总览取数层（阶段 R 全局口径）。
 *
 * 设计原则：所有「数据源降级」集中在此，页面组件只管渲染。任一源失败只置 null，
 * 互不拖累（fail-soft），绝不因为某个折叠区指标挂掉就让整页白屏。
 *
 * 契约见 dev/平台总览页面实施方案 v2.0 第十一章：
 * - 头部卡/体检数据源 = GET /api/token-usage/statistics（跨租户全局聚合，PLATFORM 级）。
 *   successRate 后端已乘 100（0~100 口径，勿再 ×100）；byUser 是 UserStats 列表，
 *   活跃成员 = 过滤空 userId 后的长度（非 Map）。
 * - 时间参数必须 ISO-8601 带 T（空格分隔 400）；不传后端默认近 7 天。
 * - 熔断 states 键 = instanceId（空则 instanceUrl），值 OPEN/HALF_OPEN/CLOSED；
 *   惰性创建语义——未被调用过的实例不在 Map 里（不是「未熔断的都在」）。
 * - 前端 url 一律不带 '/api'（request baseURL=/api）。
 */
import { getTokenUsageStatistics } from '@/api/tokenUsage'
import type { TokenUsageStatistics } from '@/types/tokenUsage'
import { getServiceStats } from '@/api/dashboard'
import { getExceptionDashboardData } from '@/api/exception'
import { getProviderCatalog, type ProviderCatalogItem } from '@/api/provider'
import { getQuotaStatus, type QuotaStatus } from '@/api/quota'
import request from '@/utils/request'
import type { RouterResponse } from '@/types'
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

export interface OverviewHeadData {
  /** 本月窗口（跨租户全局） */
  cur: TokenUsageStatistics | null
  /** 上月窗口（环比用） */
  prev: TokenUsageStatistics | null
  /** 近 24h 窗口（体检「全局失败调用」用） */
  recent24h: TokenUsageStatistics | null
}

export interface ServiceStatusData {
  stats: ServiceStats | null
  exceptions: ExceptionDashboardData | null
  /** 异常激增体检项的对照窗口（前一 24h），独立降级 */
  exceptionsPrev24h: ExceptionDashboardData | null
  health: MonitoringHealth | null
  providers: ProviderCatalogItem[] | null
  quotaStatus: QuotaStatus | null
  /** 熔断 states：键=instanceId，值=OPEN/HALF_OPEN/CLOSED（惰性创建，空 Map≠无实例） */
  circuitStates: Record<string, string> | null
}

/** ISO-8601 带 T 的时间戳（@DateTimeFormat(ISO.DATE_TIME)，空格分隔会 400） */
function isoLocal(date: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

/** 自然月窗口：offset=0 本月（start=1 号 00:00，end=次月 1 号 00:00）；offset=-1 上月 */
function monthWindow(base: Date, offsetMonths: number): { start: string; end: string } {
  const start = new Date(base.getFullYear(), base.getMonth() + offsetMonths, 1)
  const end = new Date(base.getFullYear(), base.getMonth() + offsetMonths + 1, 1)
  return { start: isoLocal(start), end: isoLocal(end) }
}

/** statistics 单窗口取数，失败返回 null（fail-soft，卡片显示「—」） */
async function statisticsFailSoft(start: string, end: string): Promise<TokenUsageStatistics | null> {
  try {
    return await getTokenUsageStatistics(start, end)
  } catch {
    return null
  }
}

/** 头部卡三窗口：本月 + 上月（环比）+ 近 24h（体检），并行取数，互不拖累 */
export async function fetchOverviewHead(): Promise<OverviewHeadData> {
  const now = new Date()
  const curWin = monthWindow(now, 0)
  const prevWin = monthWindow(now, -1)
  const win24h = { start: isoLocal(new Date(now.getTime() - 24 * 60 * 60 * 1000)), end: isoLocal(now) }
  const [cur, prev, recent24h] = await Promise.all([
    statisticsFailSoft(curWin.start, curWin.end),
    statisticsFailSoft(prevWin.start, prevWin.end),
    statisticsFailSoft(win24h.start, win24h.end)
  ])
  return { cur, prev, recent24h }
}

/** 近 30 天滚动窗口（用量图趋势折线，独立于头部卡的月窗口） */
export async function fetchUsageTrend(): Promise<TokenUsageStatistics | null> {
  const now = new Date()
  const start = isoLocal(new Date(now.getTime() - 30 * 24 * 60 * 60 * 1000))
  return statisticsFailSoft(start, isoLocal(now))
}

/** 企业侧月度租户用量行（UsageOverviewController 裸响应，按密钥归属租户汇总）。 */
export interface TenantUsageRow {
  tenantId: string
  displayName: string
  calls: number
  pricedCalls: number
  totalTokens: number
  /** 企业计价金额（内部成本测算口径），BigDecimal 序列化为字符串 */
  cost: string
}

/**
 * 企业租户用量排行（月度，billing 功能位装配端点，AUDIT 级——超管/审计员可读）。
 * 非企业版 / 未开 billing / 失败一律返回 null（租户卡整体隐藏，fail-soft）。
 */
export async function fetchTenantUsageRanking(): Promise<TenantUsageRow[] | null> {
  try {
    const res = await request.get<unknown>('/v1/enterprise/usage/overview')
    // 企业端点裸 ResponseEntity<Overview>，社区版网关包 RouterResponse——两种形态都兼容
    const body = res.data as unknown
    const payload =
      body && typeof body === 'object' && 'data' in (body as Record<string, unknown>)
        ? (body as Record<string, unknown>).data
        : body
    const tenants = (payload as { tenants?: TenantUsageRow[] } | null)?.tenants
    return Array.isArray(tenants) ? tenants : null
  } catch {
    return null
  }
}

/** 六项状态条 + 体检对照窗口：D2 + D3(近/前 24h) + D5 + D6 + D7 + 熔断 states，每源独立降级。 */
export async function fetchServiceStatus(): Promise<ServiceStatusData> {
  const end = new Date()
  const start = new Date(end.getTime() - 24 * 60 * 60 * 1000)
  const prevStart = new Date(start.getTime() - 24 * 60 * 60 * 1000)
  const [statsRes, excRes, excPrevRes, healthRes, provRes, quotaRes, circRes] = await Promise.allSettled([
    getServiceStats(),
    getExceptionDashboardData(isoLocal(start), isoLocal(end)),
    getExceptionDashboardData(isoLocal(prevStart), isoLocal(start)),
    request.get<RouterResponse<MonitoringHealth>>('/monitoring/health'),
    getProviderCatalog(),
    getQuotaStatus(),
    request.get<RouterResponse<Record<string, string>>>('/config/instance/circuit-breaker/states')
  ])
  return {
    stats: statsRes.status === 'fulfilled' ? (statsRes.value.data?.data as unknown as ServiceStats ?? null) : null,
    exceptions: excRes.status === 'fulfilled' ? (excRes.value ?? null) : null,
    exceptionsPrev24h: excPrevRes.status === 'fulfilled' ? (excPrevRes.value ?? null) : null,
    health: healthRes.status === 'fulfilled' ? (healthRes.value.data?.data ?? null) : null,
    providers: provRes.status === 'fulfilled' ? (provRes.value.data?.data ?? null) : null,
    quotaStatus: quotaRes.status === 'fulfilled' ? (quotaRes.value ?? null) : null,
    circuitStates: circRes.status === 'fulfilled' ? (circRes.value.data?.data ?? null) : null
  }
}
