<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import type { ServiceStatusData, MonitoringHealth } from '@/api/overview'
import type { ProviderCatalogItem } from '@/api/provider'
import type { ExceptionEvent } from '@/types/exception'

const props = defineProps<{
  data: ServiceStatusData
}>()

const router = useRouter()
const { t } = useI18n()

/** 网关健康：status UP/DOWN，details 按实际键渲染（无类型 Map，不假定固定组件名） */
const healthLabel = computed<string>(() => {
  const h = props.data.health
  if (!h) return t('overview.status.detailsUnavailable')
  return h.status === 'UP' ? t('overview.status.healthy') : t('overview.status.unhealthy')
})

const healthClass = computed<string>(() => {
  const h = props.data.health
  if (!h) return 'st-unknown'
  return h.status === 'UP' ? 'st-ok' : 'st-bad'
})

/** details 摘要：只挑标量值（字符串/数字/布尔）的实际键，跳过对象/数组/null，避免空项 */
const healthDetails = computed<{ key: string; value: string; bad: boolean }[]>(() => {
  const h: MonitoringHealth | null = props.data.health
  if (!h || !h.details) return []
  return Object.entries(h.details)
    .filter(([, v]) => v !== null && v !== undefined && typeof v !== 'object')
    .slice(0, 4)
    .map(([key, v]) => {
      const str = String(v)
      const bad = /down|unhealthy|false|error/i.test(str)
      return { key, value: str, bad }
    })
})

/** 厂商连接：status!==ACTIVE=停用；unhealthyCount>0=连接异常（TCP 探测，非 Key 配错）；否则正常 */
const providerStats = computed(() => {
  const list: ProviderCatalogItem[] | null = props.data.providers
  if (!list) return null
  let active = 0
  let issue = 0
  let inactive = 0
  list.forEach((p) => {
    if (p.status !== 'ACTIVE') inactive++
    else if ((p.unhealthyCount || 0) > 0) issue++
    else active++
  })
  return { total: list.length, active, issue, inactive }
})

const modelStats = computed(() => {
  const s = props.data.stats
  if (!s) return null
  return {
    models: Number(s.totalModels) || 0,
    instances: Number(s.totalInstances) || 0
  }
})

/** 近期异常：计数用 statistics.totalEvents（不是 recentEvents.length）；原文不直出 UI */
const exceptionStats = computed(() => {
  const e = props.data.exceptions
  if (!e) return null
  return { total: Number(e.statistics?.totalEvents) || 0 }
})

/**
 * 异常明细弹窗（2026-11-30 用户反馈：点「查看异常明细」跳调用观测-只看失败恒 0 条——
 * 异常事件 ≠ 调用失败记录，两个数据源口径不同）。数据源就用 dashboard 响应自带的
 * recentEvents（fail-soft 聚合已含），不再二次请求；明细就地弹窗展示。
 */
const showExceptionDialog = ref(false)
const exceptionEvents = computed<ExceptionEvent[]>(() => props.data.exceptions?.recentEvents ?? [])

/**
 * 后端 ExceptionManagementController#getRecentExceptionEvents(5) 的上限：
 * 弹窗只拿得到最近 5 条，总数请读卡片（statistics.totalEvents）。
 * 改这个常量时必须同步改后端取数上限，否则说明与实际行为不符。
 */
const RECENT_EVENT_LIMIT = 5

function openExceptions() {
  showExceptionDialog.value = true
}

/** 后端 ISO 时间转本地展示；解析失败原样返回 */
function fmtEventTime(iso: string): string {
  const d = new Date(iso)
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString()
}

const ledgerEnabled = computed<boolean | null>(() => props.data.quotaStatus?.enabled ?? null)

/**
 * 模型熔断：states 键=instanceId，值 OPEN/HALF_OPEN/CLOSED。
 * 惰性创建语义——熔断器仅在实例被调用过才存在，从未调用的实例不在 Map 里
 * （不是「未熔断的实例都在」），所以文案写「N 个模型被暂停」，禁写「N/M」。
 */
const circuitStats = computed(() => {
  const m = props.data.circuitStates
  if (!m) return null
  const open = Object.entries(m)
    .filter(([, v]) => v === 'OPEN' || v === 'HALF_OPEN')
    .map(([k]) => k)
  const names = open.slice(0, 3).join('、') + (open.length > 3 ? '…' : '')
  return { count: open.length, names }
})

function goProviders() {
  router.push('/providers')
}
function goModels() {
  router.push('/providers?tab=models')
}
function goMonitoring() {
  router.push('/settings/monitoring')
}
function goLedger() {
  router.push('/settings/global?tab=quota')
}
</script>

<template>
  <div class="status-bar">
    <!-- 1. 网关健康 -->
    <el-card class="st-card" shadow="never" @click="goProviders">
      <div class="st-title">{{ t('overview.status.gateway') }}</div>
      <div class="st-main" :class="healthClass">
        <span class="st-dot" :class="healthClass" />{{ healthLabel }}
      </div>
      <div class="st-sub">
        <template v-if="healthDetails.length">
          <span v-for="d in healthDetails" :key="d.key" :class="d.bad ? 'st-bad' : ''">
            {{ d.key }}·{{ d.value }}
          </span>
        </template>
      </div>
    </el-card>

    <!-- 2. 厂商连接 -->
    <el-card class="st-card" shadow="never" @click="goProviders">
      <div class="st-title">{{ t('overview.status.providers') }}</div>
      <div class="st-main" :class="providerStats?.issue ? 'st-warn' : 'st-ok'">
        {{ providerStats ? t('overview.status.connected', { n: providerStats.active }) : '—' }}
      </div>
      <div class="st-sub">
        <span v-if="providerStats?.issue" class="st-warn">{{ t('overview.status.connectionIssue', { n: providerStats.issue }) }}</span>
        <span v-if="providerStats?.inactive" class="st-muted">{{ t('overview.status.inactive', { n: providerStats.inactive }) }}</span>
        <span v-if="!providerStats || providerStats.total === 0" class="st-muted">—</span>
      </div>
    </el-card>

    <!-- 3. 模型与实例 -->
    <el-card class="st-card" shadow="never" @click="goModels">
      <div class="st-title">{{ t('overview.status.models') }}</div>
      <div class="st-main">
        {{ modelStats ? t('overview.status.modelsCount', { n: modelStats.models }) : '—' }}
      </div>
      <div class="st-sub">
        {{ modelStats ? t('overview.status.instances', { n: modelStats.instances }) : '' }}
      </div>
    </el-card>

    <!-- 4. 模型熔断（阶段 R 接真数据：circuit-breaker/states，跳状态监控） -->
    <el-card class="st-card" shadow="never" @click="goMonitoring">
      <div class="st-title">{{ t('overview.status.circuit') }}</div>
      <div v-if="circuitStats === null" class="st-main st-muted">—</div>
      <div v-else-if="circuitStats.count > 0" class="st-main st-bad">
        {{ t('overview.status.circuitOpen', { n: circuitStats.count }) }}
      </div>
      <div v-else class="st-main st-ok">
        <span class="st-dot st-ok" />{{ t('overview.status.circuitNone') }}
      </div>
      <div class="st-sub st-clip">{{ circuitStats?.names || t('overview.status.circuitDetail') }}</div>
    </el-card>

    <!-- 5. 近期异常（点击就地弹窗展示异常事件明细，数据源=异常事件库 recentEvents） -->
    <el-card class="st-card" shadow="never" @click="openExceptions">
      <div class="st-title">{{ t('overview.status.exceptions') }}</div>
      <div class="st-main" :class="exceptionStats?.total ? 'st-warn' : 'st-ok'">
        {{ exceptionStats ? t('overview.status.exceptionsCount', { n: exceptionStats.total }) : '—' }}
      </div>
      <div class="st-sub st-clip">
        {{ exceptionStats ? t('overview.status.exceptionsHint') : '' }}
      </div>
    </el-card>

    <!-- 6. 额度账本 -->
    <el-card class="st-card" shadow="never" @click="goLedger">
      <div class="st-title">{{ t('overview.status.ledger') }}</div>
      <div class="st-main" :class="ledgerEnabled === null ? 'st-unknown' : (ledgerEnabled ? 'st-ok' : 'st-warn')">
        <span class="st-dot" :class="ledgerEnabled === null ? 'st-unknown' : (ledgerEnabled ? 'st-ok' : 'st-warn')" />
        {{ ledgerEnabled === null ? '—' : (ledgerEnabled ? t('overview.status.ledgerOn') : t('overview.status.ledgerOff')) }}
      </div>
    </el-card>
  </div>

  <!-- 异常事件明细弹窗 -->
  <el-dialog
    v-model="showExceptionDialog"
    :title="t('overview.status.exceptions')"
    width="760px"
    append-to-body
  >
    <el-table
      v-if="exceptionEvents.length"
      :data="exceptionEvents"
      size="small"
      max-height="420"
    >
      <el-table-column :label="t('overview.status.excTime')" width="150">
        <template #default="{ row }">{{ fmtEventTime(row.occurredAt) }}</template>
      </el-table-column>
      <el-table-column :label="t('overview.status.excCode')" width="150">
        <template #default="{ row }">
          <span>{{ row.errorCode }}</span>
          <span v-if="row.httpStatus" class="exc-http">HTTP {{ row.httpStatus }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('overview.status.excType')" width="200" show-overflow-tooltip>
        <template #default="{ row }">{{ row.exceptionType }}</template>
      </el-table-column>
      <el-table-column :label="t('overview.status.excOwner')" width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ row.userId || row.apiKeyId || '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('overview.status.excMessage')" min-width="240" show-overflow-tooltip>
        <template #default="{ row }">{{ row.sanitizedMessage || row.exceptionMessage }}</template>
      </el-table-column>
      <el-table-column :label="t('overview.status.excCount')" width="70" align="right">
        <template #default="{ row }">×{{ row.occurrenceCount }}</template>
      </el-table-column>
    </el-table>
    <div v-else class="exc-empty">{{ t('overview.status.excEmpty') }}</div>
    <div class="exc-window">{{ t('overview.status.excWindow') }}</div>
    <div class="exc-window">{{ t('overview.status.excLimit', { n: RECENT_EVENT_LIMIT }) }}</div>
  </el-dialog>
</template>

<style scoped>
.status-bar {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 12px;
}

.st-card {
  cursor: pointer;
  min-height: 96px;
  transition: box-shadow 0.15s ease;
}

.st-card:hover {
  box-shadow: var(--ja-shadow);
}

.st-title {
  font-size: 13px;
  color: var(--ja-text-secondary);
  margin-bottom: 6px;
}

.st-main {
  font-size: 16px;
  font-weight: 600;
  color: var(--ja-text-primary);
  display: flex;
  align-items: center;
  gap: 6px;
}

.st-sub {
  font-size: 11px;
  color: var(--ja-text-secondary);
  margin-top: 4px;
  display: flex;
  flex-wrap: wrap;
  gap: 4px 8px;
}

.st-clip {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.st-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: inline-block;
  flex: 0 0 auto;
}

.st-ok {
  color: var(--ja-success);
}

.st-dot.st-ok {
  background: var(--ja-success);
}

.st-warn {
  color: var(--ja-warning);
}

.st-dot.st-warn {
  background: var(--ja-warning);
}

.st-bad {
  color: var(--ja-danger);
}

.st-dot.st-bad {
  background: var(--ja-danger);
}

.st-unknown {
  color: var(--ja-text-secondary);
}

.st-dot.st-unknown {
  background: var(--ja-text-placeholder);
}

.st-muted {
  color: var(--ja-text-secondary);
}

.exc-http {
  margin-left: 6px;
  font-size: 11px;
  color: var(--ja-text-secondary);
}

.exc-empty {
  padding: 32px 0;
  text-align: center;
  color: var(--ja-text-secondary);
}

.exc-window {
  margin-top: 10px;
  font-size: 11px;
  color: var(--ja-text-secondary);
}

@media (max-width: 1400px) {
  .status-bar {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 800px) {
  .status-bar {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
