<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { ref, computed, watch, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { fetchOverviewHead, fetchServiceStatus, fetchUsageTrend, fetchTenantUsageRanking, type OverviewHeadData, type ServiceStatusData, type TenantUsageRow } from '@/api/overview'
import { getJwtAccounts } from '@/api/account'
import { useEnterpriseStore } from '@/stores/enterprise'
import { useTenantStore } from '@/stores/tenant'
import { usePlatformHealthCheck } from './composables/usePlatformHealthCheck'
import HeaderCards from './components/HeaderCards.vue'
import ServiceStatusBar from './components/ServiceStatusBar.vue'
import TodoPanel from './components/TodoPanel.vue'
import UsageCharts from './components/UsageCharts.vue'
import QuotaForecastCard from './components/QuotaForecastCard.vue'
import RankingPanel, { type DeptUsageRow } from './components/RankingPanel.vue'
import type { TokenUsageStatistics, UserStats } from '@/types/tokenUsage'

const loading = ref(true)
const head = ref<OverviewHeadData>({ cur: null, prev: null, recent24h: null })
const trend = ref<TokenUsageStatistics | null>(null)
const status = ref<ServiceStatusData>({
  stats: null,
  exceptions: null,
  exceptionsPrev24h: null,
  health: null,
  providers: null,
  quotaStatus: null,
  circuitStates: null
})

/** userId → department（jwt_accounts 全局账号表，空串=账号未填部门） */
const deptByUser = ref<Map<string, string>>(new Map())
/** 企业租户用量排行原始数据；null=端点不可用（非企业版/未开 billing/失败） */
const tenants = ref<TenantUsageRow[] | null>(null)

/**
 * 全局统计口径：token=Token 用量（默认），cost=费用金额。
 * 仅当 basicPricing 功能位开启且本月窗口有已定价用量时允许切费用——
 * 未配置价格时强制 token，避免全员看到 ¥0 冒充真实花费（未定价≠¥0）。
 */
type Metric = 'token' | 'cost'
const metric = ref<Metric>('token')
const enterpriseStore = useEnterpriseStore()
const costAvailable = computed<boolean>(() =>
  enterpriseStore.basicPricing && Number(head.value.cur?.pricedCount ?? 0) > 0
)
const effectiveMetric = computed<Metric>(() => costAvailable.value ? metric.value : 'token')
// 价格被撤销 / 窗口无已定价用量时自动回退 token，防止停留在已失效的费用视图
watch(costAvailable, (ok) => { if (!ok) metric.value = 'token' })
const tenantStore = useTenantStore()
const { t } = useI18n()
const { checks } = usePlatformHealthCheck(head, status)

/** 金额字符串 → 数字；未定价(null)/非法 → 0（仅用于排序，不用于展示） */
const costNum = (v?: string | null): number => {
  const n = Number(v)
  return Number.isFinite(n) ? n : 0
}

/**
 * 用户 Top5：费用模式按 cost 降序（未定价用量不计入排名），否则按 Token 降序。
 * byUser 的 userId 即密钥持有人，天然含密钥用量。
 */
const topUsers = computed<UserStats[]>(() =>
  [...(head.value.cur?.byUser ?? [])]
    .filter(u => !!u.userId)
    .filter(u => effectiveMetric.value === 'token' || costNum(u.cost) > 0)
    .sort((a, b) => effectiveMetric.value === 'cost'
      ? costNum(b.cost) - costNum(a.cost)
      : b.totalTokens - a.totalTokens)
    .slice(0, 5)
)

/**
 * 部门汇总：userId → jwt_accounts.department（密钥→持有人→部门链由 recorder 的 userId 语义保证）。
 * 费用模式累加各部门 cost 并按金额降序，未定价用量不计入。
 */
const deptRows = computed<DeptUsageRow[]>(() => {
  const byName = new Map<string, { tokens: number; cost: number; calls: number; users: Set<string> }>()
  for (const u of head.value.cur?.byUser ?? []) {
    if (!u.userId) continue
    if (effectiveMetric.value === 'cost' && costNum(u.cost) <= 0) continue
    const dept = deptByUser.value.get(u.userId)?.trim() || null
    const key = dept ?? '__unassigned__'
    const row = byName.get(key) ?? { tokens: 0, cost: 0, calls: 0, users: new Set<string>() }
    row.tokens += u.totalTokens
    row.cost += costNum(u.cost)
    row.calls += u.requestCount
    row.users.add(u.userId)
    byName.set(key, row)
  }
  return [...byName.entries()]
    .map(([key, v]) => ({
      name: key === '__unassigned__' ? null : key,
      tokens: v.tokens,
      cost: v.cost > 0 ? v.cost.toFixed(2) : null,
      calls: v.calls,
      users: v.users.size
    }))
    .sort((a, b) => effectiveMetric.value === 'cost'
      ? costNum(b.cost) - costNum(a.cost)
      : b.tokens - a.tokens)
    .slice(0, 5)
})

/** 租户卡显示条件：企业版 billing 功能位 + 多租户部署（单租户排行无意义） */
const showTenantCard = computed(() => enterpriseStore.billing && tenantStore.deploymentTenantCount > 1)
/** 租户 Top5：按金额降序（金额=经营关切主维度），端点不可用时整卡隐藏 */
const tenantTop = computed<TenantUsageRow[] | null>(() => {
  if (!showTenantCard.value || tenants.value === null) return null
  return [...tenants.value]
    .sort((a, b) => Number(b.cost || 0) - Number(a.cost || 0))
    .slice(0, 5)
})

async function load() {
  loading.value = true
  try {
    // 能力探测就绪后再判门控（ensureLoaded 幂等）：社区版 billing=false 时
    // 绝不请求 /v1/enterprise/usage/overview——OSS 版端点不存在，必然 404 刷控制台错误。
    await enterpriseStore.ensureLoaded()
    // 三批取数彼此独立降级，任一批失败不影响另一批
    const [headData, statusData] = await Promise.all([
      fetchOverviewHead(),
      fetchServiceStatus()
    ])
    head.value = headData
    status.value = statusData
    // 用量图 30 天滚动窗独立降级（byDay 折线），失败只显示空态
    trend.value = await fetchUsageTrend()
    // 排行数据源：accounts（部门映射，ADMIN 级）+ 企业租户 overview（billing 门控），各自 fail-soft
    const [accountsRes, tenantRes] = await Promise.allSettled([
      getJwtAccounts(),
      // 企业版才装配的端点：billing 未解锁直接短路不发请求（多租户判断只影响卡片显示，
      // 不影响请求——企业版单租户也要拉数据，交给 showTenantCard 隐藏整卡）
      enterpriseStore.billing ? fetchTenantUsageRanking() : Promise.resolve(null)
    ])
    if (accountsRes.status === 'fulfilled') {
      deptByUser.value = new Map(
        (accountsRes.value ?? []).map(a => [a.username, a.department ?? ''])
      )
    }
    if (tenantRes.status === 'fulfilled') {
      tenants.value = tenantRes.value
    }
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <div v-loading="loading" class="overview-page">
    <!-- 全局统计口径切换：仅配置价格且有已定价用量时出现；未配置价格时不可见 -->
    <div v-if="costAvailable" class="metric-bar">
      <span class="metric-label">{{ t('overview.metric.label') }}</span>
      <el-radio-group v-model="metric" size="small">
        <el-radio-button value="token">{{ t('overview.metric.token') }}</el-radio-button>
        <el-radio-button value="cost">{{ t('overview.metric.cost') }}</el-radio-button>
      </el-radio-group>
    </div>

    <!-- 区块 A：本月四卡（调用 / 成功率 / Token / 活跃成员·全平台） -->
    <HeaderCards :cur="head.cur" :prev="head.prev" :metric="effectiveMetric" />

    <!-- 区块 D1：近 30 天用量趋势折线（2026-11-30 布局调整：趋势紧跟头部卡） -->
    <UsageCharts :cur="head.cur" :trend="trend" :metric="effectiveMetric" section="trend" />

    <!-- 区块 F：月度排行（用户明文 Top5 / 部门汇总 / 租户 Top5·企业版含金额） -->
    <RankingPanel :top-users="topUsers" :depts="deptRows" :tenants="tenantTop" :metric="effectiveMetric" />

    <!-- 区块 D2：模型用量 Top5 + 按用途类型分布（与排行行换位） -->
    <UsageCharts :cur="head.cur" :trend="trend" :metric="effectiveMetric" section="models" />

    <!-- 区块 D3：配额触顶预测（v0.3.0「看得更清」V0-3，只读 OPS） -->
    <QuotaForecastCard :metric="effectiveMetric" />

    <!-- 区块 B：六项状态条（网关 / 厂商 / 模型 / 熔断 / 异常 / 账本）——移至页面底部 -->
    <ServiceStatusBar :data="status" />

    <!-- 区块 C：平台体检（派生 + ≤1 新增请求，全绿显「一切正常」）——移至页面底部 -->
    <TodoPanel :checks="checks" />
  </div>
</template>

<style scoped>
.overview-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-height: 300px;
}

.metric-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 12px;
  background: var(--el-fill-color-lighter, #f5f7fa);
  border-radius: 6px;
}

.metric-label {
  font-size: 13px;
  color: var(--ja-text-secondary, #606266);
  font-weight: 600;
}
</style>
