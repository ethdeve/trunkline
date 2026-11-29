/**
 * 区块 C 待办数据合成。
 *
 * 口径来源（勿凭空改）：
 * - 密钥 expiringSoon/unused：照抄 ApiKeyManagement.vue 的 keyStats（remainingDays>0 && <=7 && !expired / totalRequests===0）。
 * - 额度预警：账本 enabled 后对设了 monthlyTokenLimit 的密钥逐个 getQuotaUsage({apiKeyId, window:'MONTH'})，
 *   used=ΣtokenCount，used/limit；Top3，≥95% 红 / ≥80% 黄。fetchKeyMonthlyUsage 是组件内函数，这里自行实现 N 查。
 * - 失败调用：cur.failedCount，>0 显示「本月失败 N 次」。
 * - 部门空档：直接筛 cur.departments 中 department==='未分配部门' && company===false 累加 userCount
 *   （GroupUsage 无独立 department 字段，不能用 groups 对比）。
 */
import { ref, computed, type Ref } from 'vue'
import type { TeamUsageVO } from '@/api/billing'
import type { QuotaStatus } from '@/api/quota'
import { fetchApiKeys, fetchKeyUsage } from '@/api/overview'
import type { ApiKeyVO } from '@/types'

export type TodoSeverity = 'danger' | 'warning' | 'info'
export interface TodoItem {
  key: string
  /** i18n key（overview.todo.*） */
  labelKey: string
  params?: Record<string, string | number>
  severity: TodoSeverity
  /** 跳转路由 */
  to: string
}

interface QuotaWarn {
  keyId: string
  name: string
  pct: number
}

const UNASSIGNED_DEPARTMENT = '未分配部门'

export function useOverviewTodo(
  cur: Ref<TeamUsageVO | null>,
  quotaStatus: Ref<QuotaStatus | null>
) {
  const keys = ref<ApiKeyVO[]>([])
  const quotaWarns = ref<QuotaWarn[]>([])
  const loaded = ref(false)

  async function load() {
    keys.value = await fetchApiKeys()
    quotaWarns.value = []

    const enabled = quotaStatus.value?.enabled === true
    if (enabled) {
      // 仅查设了月度上限的密钥（limit<=0 不参与预警）
      const limited = keys.value.filter((k) => Number(k.monthlyTokenLimit) > 0)
      const results = await Promise.all(limited.map(async (k) => {
        const limit = Number(k.monthlyTokenLimit)
        const rows = await fetchKeyUsage(k.keyId)
        const used = rows.reduce((sum, r) => sum + (Number(r.tokenCount) || 0), 0)
        const pct = limit > 0 ? Math.round((used / limit) * 100) : 0
        return { keyId: k.keyId, name: k.description || k.keyId, pct }
      }))
      // Top3，仅保留 ≥80% 的，按 pct 降序
      quotaWarns.value = results
        .filter((r) => r.pct >= 80)
        .sort((a, b) => b.pct - a.pct)
        .slice(0, 3)
    }
    loaded.value = true
  }

  const todos = computed<TodoItem[]>(() => {
    const result: TodoItem[] = []
    const usage = cur.value

    // 1) 密钥 7 天内到期
    const expiring = keys.value.filter((k) => {
      const days = Number(k.remainingDays)
      return days > 0 && days <= 7 && !k.expired
    }).length
    if (expiring > 0) {
      result.push({
        key: 'expiring',
        labelKey: 'overview.todo.keysExpiring',
        params: { n: expiring },
        severity: 'warning',
        to: '/all-keys'
      })
    }

    // 2) 发了没人用的密钥
    const unused = keys.value.filter((k) => Number(k.totalRequests) === 0).length
    if (unused > 0) {
      result.push({
        key: 'unused',
        labelKey: 'overview.todo.keysUnused',
        params: { n: unused },
        severity: 'info',
        to: '/all-keys'
      })
    }

    // 3) 额度预警（Top3）
    quotaWarns.value.forEach((w) => {
      result.push({
        key: `quota-${w.keyId}`,
        labelKey: 'overview.todo.quotaWarn',
        params: { name: w.name, pct: w.pct },
        severity: w.pct >= 95 ? 'danger' : 'warning',
        to: '/all-keys'
      })
    })

    // 4) 本月失败调用
    const failed = Number(usage?.failedCount) || 0
    if (failed > 0) {
      result.push({
        key: 'failed',
        labelKey: 'overview.todo.failed',
        params: { n: failed },
        severity: 'warning',
        to: '/observability?view=failed'
      })
    }

    // 5) 有用量但没填部门
    if (usage?.departments) {
      const gap = usage.departments
        .filter((d) => d.department === UNASSIGNED_DEPARTMENT && d.company === false)
        .reduce((sum, d) => sum + (Number(d.userCount) || 0), 0)
      if (gap > 0) {
        result.push({
          key: 'deptGap',
          labelKey: 'overview.todo.deptGap',
          params: { n: gap },
          severity: 'info',
          to: '/team'
        })
      }
    }

    // 全部清空：给一条友好说明（额度账本关闭时也提示）
    if (result.length === 0) {
      if (quotaStatus.value?.enabled !== true) {
        result.push({
          key: 'ledgerOff',
          labelKey: 'overview.todo.ledgerOff',
          severity: 'info',
          to: '/settings/global?tab=quota'
        })
      } else {
        result.push({
          key: 'allClear',
          labelKey: 'overview.todo.allClear',
          severity: 'info',
          to: '/team'
        })
      }
    }

    return result
  })

  return { todos, loaded, load }
}
