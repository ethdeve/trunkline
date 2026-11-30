/**
 * 区块 C 平台体检（阶段 R 重做，设计 v2.0/实施方案 v2.0 十二章 R3）。
 *
 * 语义换轨：从「租户运营待办清单」（密钥到期/闲置/额度预警/部门空档，N+1）到
 * 「平台体检报告」——只列「现在不对劲的事」，每条 = 异常描述 + 跳哪处理；
 * 全部正常时显示「平台一切正常」而不是一排 0。
 *
 * 数据纪律：五个体检项全部由区块 A/B 已取数据派生，仅异常激增多 1 次前窗调用，
 * 消除旧待办的按密钥 N+1。租户内运营事项不迁移不保留（团队用量/全部密钥页是它们的家）。
 */
import { computed, type Ref } from 'vue'
import type { OverviewHeadData, ServiceStatusData } from '@/api/overview'

export type CheckSeverity = 'danger' | 'warning' | 'info'

export interface HealthCheckItem {
  key: string
  /** i18n key（overview.check.*） */
  labelKey: string
  params?: Record<string, string | number>
  severity: CheckSeverity
  /** 处理入口路由 */
  to: string
}

/** 异常激增阈值（设计 v2.1 F5 定死）：近 24h > 前 24h × 2 且 ≥ 5 条，双条件防低基数误报 */
const SPIKE_RATIO = 2
const SPIKE_MIN = 5

export function usePlatformHealthCheck(
  head: Ref<OverviewHeadData>,
  status: Ref<ServiceStatusData>
) {
  const checks = computed<HealthCheckItem[]>(() => {
    const items: HealthCheckItem[] = []
    const s = status.value

    // ① 厂商连接异常（D6 unhealthyCount：TCP 探测失败语义，非 Key 配错）
    const broken = (s.providers ?? []).filter(
      (p) => p.status === 'ACTIVE' && (p.unhealthyCount || 0) > 0
    )
    if (broken.length > 0) {
      items.push({
        key: 'providerIssue',
        labelKey: 'overview.check.providerIssue',
        params: { n: broken.length },
        severity: 'warning',
        to: '/providers'
      })
    }

    // ② 健康组件 DOWN（D5：整体 DOWN 才报；UP 时 details 里的降级项由状态条摘要呈现）
    if (s.health && s.health.status === 'DOWN') {
      items.push({
        key: 'healthDown',
        labelKey: 'overview.check.healthDown',
        severity: 'danger',
        to: '/settings/monitoring'
      })
    }

    // ③ 模型熔断（states 派生：OPEN/HALF_OPEN 计数）
    const circuitOpen = Object.entries(s.circuitStates ?? {}).filter(
      ([, v]) => v === 'OPEN' || v === 'HALF_OPEN'
    ).length
    if (circuitOpen > 0) {
      items.push({
        key: 'circuitOpen',
        labelKey: 'overview.check.circuitOpen',
        params: { n: circuitOpen },
        severity: 'danger',
        to: '/settings/monitoring'
      })
    }

    // ④ 异常激增（D3 近窗 vs 前窗，双阈值）
    const curEvents = Number(s.exceptions?.statistics?.totalEvents) || 0
    const prevEvents = Number(s.exceptionsPrev24h?.statistics?.totalEvents) || 0
    if (curEvents > prevEvents * SPIKE_RATIO && curEvents >= SPIKE_MIN) {
      items.push({
        key: 'exceptionSpike',
        labelKey: 'overview.check.exceptionSpike',
        params: { n: curEvents, prev: prevEvents },
        severity: 'warning',
        to: '/observability'
      })
    }

    // ⑤ 全局失败调用（24h statistics failedRequests）
    const failed = Number(head.value.recent24h?.failedRequests) || 0
    if (failed > 0) {
      items.push({
        key: 'globalFailed',
        labelKey: 'overview.check.globalFailed',
        params: { n: failed },
        severity: 'info',
        to: '/observability?view=failed'
      })
    }

    return items
  })

  return { checks }
}
