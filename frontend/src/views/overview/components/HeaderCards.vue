<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import type { TokenUsageStatistics } from '@/types/tokenUsage'

/**
 * 区块 A 头部四卡（阶段 R 全局口径）。
 *
 * 口径（实施方案 v2.0 十一章，勿凭空改）：
 * - 数据源 statistics 为跨租户全局聚合；successRate 后端已乘 100（0~100），阈值直接用
 *   99/95/90——与旧 billing D1 的 0~1 口径不同，禁止再 ×100。
 * - 活跃成员 = byUser 过滤空 userId 后的长度（UserStats 列表派生，非现成字段）。
 * - 零样本（totalRequests<=0）≠ 全失败：成功率不判级显示「—」（沿用真机实测订正 9.3#1）。
 */
const props = defineProps<{
  cur: TokenUsageStatistics | null
  prev: TokenUsageStatistics | null
}>()

const router = useRouter()
const { t } = useI18n()

/** 大数缩写（与 TeamUsageView 的 formatCompact 同口径） */
function formatCompact(value?: number): string {
  const n = Number(value) || 0
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)}M`
  if (n >= 1_000) return `${(n / 1_000).toFixed(1)}K`
  return n.toLocaleString('zh-CN')
}

/** 活跃成员：byUser 过滤空 userId 后计数（匿名/系统调用无用户上下文不占席位） */
function activeUserCount(s: TokenUsageStatistics | null): number {
  return (s?.byUser ?? []).filter((u) => !!u.userId && String(u.userId).trim().length > 0).length
}

/** 环比：(cur - prev) / prev。上月无数据（null 或零值）→ null 显示「上月 —」。禁止 || 0 兜底后除法。 */
function delta(curVal: number | undefined, prevVal: number | undefined): number | null {
  const prevN = Number(prevVal) || 0
  if (prevN <= 0) return null
  const curN = Number(curVal) || 0
  return ((curN - prevN) / prevN) * 100
}

function fmtDelta(d: number | null): string {
  if (d === null) return t('overview.head.noPrev')
  const sign = d > 0 ? '+' : ''
  return t('overview.head.vsPrevMonth', { n: `${sign}${d.toFixed(1)}%` })
}

function deltaClass(d: number | null): string {
  if (d === null) return 'delta-muted'
  if (d > 0) return 'delta-up'
  if (d < 0) return 'delta-down'
  return 'delta-muted'
}

/** 成功率后端 0~100（TokenUsageService:376 已乘），阈值 99/95/90 直用；零样本不判级 */
const rate = computed<number | null>(() => {
  if (!props.cur || props.cur.successRate == null) return null
  return Number(props.cur.successRate)
})

const ratePct = computed<string>(() => {
  if (rate.value === null || !props.cur || (props.cur.totalRequests ?? 0) <= 0) return '—'
  return `${rate.value.toFixed(1)}%`
})

const rateLevel = computed<string>(() => {
  const r = rate.value
  if (r === null) return ''
  // 本月零调用时 successRate=0 是「无样本」而非「全失败」，不判红显示异常
  if (!props.cur || (props.cur.totalRequests ?? 0) <= 0) return ''
  if (r >= 99) return 'good'
  if (r >= 95) return 'fair'
  if (r >= 90) return 'warn'
  return 'bad'
})

const rateLabel = computed<string>(() => {
  const lv = rateLevel.value
  return lv ? t(`overview.successRateLevel.${lv}`) : ''
})

const curUsers = computed<number>(() => activeUserCount(props.cur))
const prevUsers = computed<number>(() => activeUserCount(props.prev))

const tokenMix = computed<string>(() => {
  if (!props.cur) return ''
  return t('overview.head.tokenMix', {
    p: formatCompact(props.cur.totalPromptTokens),
    c: formatCompact(props.cur.totalCompletionTokens)
  })
})

function goUsage() {
  router.push('/team')
}
function goObservability() {
  router.push('/observability')
}
</script>

<template>
  <div class="head-cards">
    <el-card class="head-card" shadow="never" @click="goUsage">
      <div class="hc-label">{{ t('overview.head.calls') }}</div>
      <div class="hc-value">{{ props.cur ? (props.cur.totalRequests ?? 0).toLocaleString('zh-CN') : '—' }}</div>
      <div class="hc-delta" :class="deltaClass(delta(props.cur?.totalRequests, props.prev?.totalRequests))">
        {{ fmtDelta(delta(props.cur?.totalRequests, props.prev?.totalRequests)) }}
      </div>
    </el-card>

    <el-card class="head-card" shadow="never" @click="goObservability">
      <div class="hc-label">{{ t('overview.head.successRate') }}</div>
      <div class="hc-value" :class="rateLevel ? `rate-${rateLevel}` : ''">{{ ratePct }}</div>
      <div class="hc-delta">
        <span v-if="rateLevel" class="rate-badge" :class="`rate-${rateLevel}`">{{ rateLabel }}</span>
        <span v-else class="delta-muted">{{ t('overview.head.noData') }}</span>
      </div>
    </el-card>

    <el-card class="head-card" shadow="never" @click="goUsage">
      <div class="hc-label">{{ t('overview.head.tokens') }}</div>
      <div class="hc-value">{{ props.cur ? formatCompact(props.cur.totalTokens) : '—' }}</div>
      <div class="hc-delta" :class="deltaClass(delta(props.cur?.totalTokens, props.prev?.totalTokens))">
        {{ fmtDelta(delta(props.cur?.totalTokens, props.prev?.totalTokens)) }}
        <span v-if="tokenMix" class="hc-mix">{{ tokenMix }}</span>
      </div>
    </el-card>

    <el-card class="head-card" shadow="never" @click="goUsage">
      <div class="hc-label">{{ t('overview.head.activeUsers') }}</div>
      <div class="hc-value">{{ props.cur ? curUsers.toLocaleString('zh-CN') : '—' }}</div>
      <div class="hc-delta" :class="deltaClass(delta(curUsers, prevUsers))">
        {{ fmtDelta(delta(curUsers, prevUsers)) }}
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.head-cards {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.head-card {
  cursor: pointer;
  transition: box-shadow 0.15s ease;
}

.head-card:hover {
  box-shadow: var(--ja-shadow);
}

.hc-label {
  font-size: 13px;
  color: var(--ja-text-secondary);
}

.hc-value {
  font-size: 26px;
  font-weight: 600;
  color: var(--ja-text-primary);
  margin: 6px 0;
}

.hc-delta {
  font-size: 12px;
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.hc-mix {
  color: var(--ja-text-secondary);
  font-weight: 400;
}

.delta-up {
  color: var(--ja-success);
}

.delta-down {
  color: var(--ja-danger);
}

.delta-muted {
  color: var(--ja-text-secondary);
}

.rate-good {
  color: var(--ja-success);
}

.rate-fair {
  color: var(--ja-primary);
}

.rate-warn {
  color: var(--ja-warning);
}

.rate-bad {
  color: var(--ja-danger);
}

.rate-badge {
  font-weight: 600;
}

@media (max-width: 1200px) {
  .head-cards {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
