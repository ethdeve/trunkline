<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { ref, computed, watch, onBeforeUnmount, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import echarts, { type EChartsOption, type ECharts } from '@/utils/echarts'
import { useChartTheme } from '@/composables/useChartTheme'
import { formatMoney } from '@/utils/format'
import type { TokenUsageStatistics } from '@/types/tokenUsage'

/**
 * 区块 D 用量速览（阶段 R 全局维度，实施方案 v2.0 十二章 R4）：
 * byDay 趋势折线（近 30 天，双序列调用/Token）+ byModel Top5 条形 + byServiceType 饼图。
 * byProvider 条形图列 P2 可选（评审 F6 降级），数据字段现成随时补。
 * 折线日期轴需前端补齐连续日（byDay 只返回有数据的日期，空窗日缺行会断轴）。
 */
const props = defineProps<{
  cur: TokenUsageStatistics | null
  trend: TokenUsageStatistics | null
  /**
   * 渲染分段（2026-11-30 用户布局调整）：trend=仅趋势折线卡；models=仅模型 Top5+用途分布行；
   * 缺省=全部渲染（向后兼容）。页面上趋势在排行上方、模型 Top5 段在其下方。
   */
  section?: 'trend' | 'models'
  /** 全局统计口径；cost 时三张图改用快照金额（按金额排序/分布） */
  metric?: 'token' | 'cost'
}>()

const router = useRouter()
const { t } = useI18n()
const { chartTheme } = useChartTheme()

const lineRef = ref<HTMLElement | null>(null)
const barRef = ref<HTMLElement | null>(null)
const pieRef = ref<HTMLElement | null>(null)
let lineChart: ECharts | null = null
let barChart: ECharts | null = null
let pieChart: ECharts | null = null

/** 无用量时不渲染空白轴线/空心环，改显示空态文案（零样本 ≠ 全零分布） */
const hasTokenUsage = computed<boolean>(() =>
  (props.cur?.totalRequests ?? 0) > 0 ||
  (props.cur?.byModel || []).some((r) => (Number(r.totalTokens) || 0) > 0)
)
/** 费用模式：本月有已计价用量才渲染图表 */
const hasCostUsage = computed<boolean>(() =>
  (props.cur?.byModel || []).some((r) => costNum(r.cost) > 0) ||
  (props.cur?.byServiceType || []).some((r) => costNum(r.cost) > 0) ||
  (props.trend?.byDay || []).some((r) => costNum(r.cost) > 0)
)
const hasUsage = computed<boolean>(() => isCost.value ? hasCostUsage.value : hasTokenUsage.value)

/** 大数缩写（与 TeamUsageView 的 formatCompact 同口径） */
function formatCompact(value?: number): string {
  const n = Number(value) || 0
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)}M`
  if (n >= 1_000) return `${(n / 1_000).toFixed(1)}K`
  return n.toLocaleString('zh-CN')
}

const isCost = computed<boolean>(() => props.metric === 'cost')

/** 金额数值（未定价→0，仅用于排序与图表值） */
const costNum = (v?: string | null): number => {
  const n = Number(v)
  return Number.isFinite(n) ? n : 0
}

/** 费用模式：轴上金额缩写（¥1.2K / ¥320），保留可读的大数缩写 */
function formatAxisMoney(value: number): string {
  const n = Number(value) || 0
  if (n >= 1_000_000) return `¥${(n / 1_000_000).toFixed(1)}M`
  if (n >= 1_000) return `¥${(n / 1_000).toFixed(1)}K`
  return `¥${n.toFixed(0)}`
}

/** 容器 0 尺寸守卫 */
const chartSized = (el: HTMLElement, render: () => void, tries = 0): void => {
  if (el.clientWidth > 0 && el.clientHeight > 0) {
    render()
    return
  }
  if (tries < 5) requestAnimationFrame(() => chartSized(el, render, tries + 1))
}

/** 近 30 天连续日期键（本地时区），供补齐空窗日 */
function last30DayKeys(): string[] {
  const pad = (n: number) => String(n).padStart(2, '0')
  const keys: string[] = []
  for (let i = 29; i >= 0; i--) {
    const d = new Date(Date.now() - i * 24 * 60 * 60 * 1000)
    keys.push(`${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`)
  }
  return keys
}

function renderCharts() {
  if (!hasUsage.value) return
  const c = chartTheme.value

  // 折线图：byDay 双序列（调用数左轴 / Token 右轴），空窗日补 0
  if (lineRef.value) {
    chartSized(lineRef.value, () => {
      if (!lineChart) lineChart = echarts.init(lineRef.value!)
      const dayMap = new Map<string, { req: number; tok: number; cost: number }>()
      ;(props.trend?.byDay || []).forEach((r) => {
        const key = String(r.date || '').slice(0, 10)
        if (key) dayMap.set(key, {
          req: Number(r.requestCount) || 0,
          tok: Number(r.totalTokens) || 0,
          cost: costNum(r.cost)
        })
      })
      const days = last30DayKeys()
      const reqSeries = days.map((d) => dayMap.get(d)?.req ?? 0)
      const tokSeries = days.map((d) => isCost.value ? (dayMap.get(d)?.cost ?? 0) : (dayMap.get(d)?.tok ?? 0))
      const valueAxisFormatter = (v: number) => isCost.value ? formatAxisMoney(v) : formatCompact(v)
      const option: EChartsOption = {
        tooltip: { trigger: 'axis' },
        legend: { bottom: 0, textStyle: { color: c.textColor } },
        grid: { left: 8, right: 16, top: 16, bottom: 36, containLabel: true },
        xAxis: { type: 'category', data: days, axisLabel: { color: c.textColor, formatter: (v: string) => v.slice(5) } },
        yAxis: [
          { type: 'value', axisLabel: { color: c.textColor, formatter: (v: number) => formatCompact(v) } },
          { type: 'value', axisLabel: { color: c.textColor, formatter: valueAxisFormatter }, splitLine: { show: false } }
        ],
        series: [
          { name: t('overview.usage.callsSeries'), type: 'line', smooth: true, showSymbol: false, data: reqSeries, itemStyle: { color: c.primary } },
          {
            name: isCost.value ? t('overview.usage.costSeries') : t('overview.usage.tokensSeries'),
            type: 'line', smooth: true, showSymbol: false, yAxisIndex: 1, data: tokSeries,
            itemStyle: { color: c.success }
          }
        ]
      }
      lineChart!.setOption(option, true)
    })
  }

  // 条形图：模型 Top5（按 totalTokens，副标签调用数）
  if (barRef.value) {
    chartSized(barRef.value, () => {
      if (!barChart) barChart = echarts.init(barRef.value!)
      const rows = (props.cur?.byModel || [])
        .filter((r) => !!r.modelName)
        .filter((r) => !isCost.value || costNum(r.cost) > 0)
        .slice()
        .sort((a, b) => isCost.value
          ? costNum(b.cost) - costNum(a.cost)
          : (Number(b.totalTokens) || 0) - (Number(a.totalTokens) || 0))
        .slice(0, 5)
        .reverse()
      const barValue = (r: typeof rows[number]): number => isCost.value ? costNum(r.cost) : (Number(r.totalTokens) || 0)
      const barLabel = (v: number): string => isCost.value ? formatMoney(v) : formatCompact(v)
      const option: EChartsOption = {
        tooltip: {
          trigger: 'axis',
          axisPointer: { type: 'shadow' },
          formatter: (ps: any) => {
            const p = Array.isArray(ps) ? ps[0] : ps
            const row = rows[p.dataIndex]
            const req = row ? Number(row.requestCount) || 0 : 0
            return `${p.name}<br/>${t('overview.usage.requestsCount', { n: req })}`
          }
        },
        grid: { left: 8, right: 60, top: 8, bottom: 8, containLabel: true },
        xAxis: { type: 'value', axisLabel: { color: c.textColor, formatter: (v: number) => isCost.value ? formatAxisMoney(v) : formatCompact(v) } },
        yAxis: {
          type: 'category',
          data: rows.map((r) => r.modelName),
          axisLabel: { color: c.textColor }
        },
        series: [{
          type: 'bar',
          data: rows.map(barValue),
          itemStyle: { color: c.primary },
          label: {
            show: true,
            position: 'right',
            color: c.textColor,
            formatter: (p: any) => barLabel(p.value)
          }
        }]
      }
      barChart!.setOption(option, true)
    })
  }

  // 饼图：按服务类型分布（totalTokens）
  if (pieRef.value) {
    chartSized(pieRef.value, () => {
      if (!pieChart) pieChart = echarts.init(pieRef.value!)
      const rows = (props.cur?.byServiceType || [])
        .map((r) => ({
          name: r.serviceType,
          value: isCost.value ? costNum(r.cost) : (Number(r.totalTokens) || 0)
        }))
        .filter((r) => r.value > 0)
      const option: EChartsOption = {
        tooltip: { trigger: 'item' },
        legend: { bottom: 0, textStyle: { color: c.textColor } },
        series: [{
          type: 'pie',
          radius: ['40%', '70%'],
          avoidLabelOverlap: true,
          itemStyle: { borderColor: c.textColor, borderWidth: 1 },
          label: { show: false },
          data: rows
        }]
      }
      pieChart!.setOption(option, true)
    })
  }
}

const onResize = () => {
  lineChart?.resize()
  barChart?.resize()
  pieChart?.resize()
}

onMounted(() => {
  renderCharts()
  window.addEventListener('resize', onResize)
})

watch(() => [props.cur, props.trend, props.metric], renderCharts)
watch(chartTheme, renderCharts)

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  lineChart?.dispose()
  barChart?.dispose()
  pieChart?.dispose()
  lineChart = null
  barChart = null
  pieChart = null
})

function goTeam() {
  router.push('/team')
}
</script>

<template>
  <div class="usage-charts" @click="goTeam">
    <el-card v-if="props.section !== 'models'" class="chart-card chart-card-wide" shadow="never">
      <template #header><span class="chart-title">{{ t('overview.usage.trend') }}</span></template>
      <div v-if="hasUsage" ref="lineRef" class="chart-box" />
      <div v-else class="chart-empty">{{ isCost ? t('overview.usage.noCost') : t('overview.usage.noUsage') }}</div>
    </el-card>
    <div v-if="props.section !== 'trend'" class="chart-pair">
      <el-card class="chart-card" shadow="never">
        <template #header><span class="chart-title">{{ t('overview.usage.topModels') }}</span></template>
        <div v-if="hasUsage" ref="barRef" class="chart-box" />
        <div v-else class="chart-empty">{{ isCost ? t('overview.usage.noCost') : t('overview.usage.noUsage') }}</div>
      </el-card>
      <el-card class="chart-card" shadow="never">
        <template #header><span class="chart-title">{{ t('overview.usage.byType') }}</span></template>
        <div v-if="hasUsage" ref="pieRef" class="chart-box" />
        <div v-else class="chart-empty">{{ isCost ? t('overview.usage.noCost') : t('overview.usage.noUsage') }}</div>
      </el-card>
    </div>
  </div>
</template>

<style scoped>
.usage-charts {
  display: flex;
  flex-direction: column;
  gap: 16px;
  cursor: pointer;
}

.chart-pair {
  display: grid;
  grid-template-columns: 3fr 2fr;
  gap: 16px;
}

.chart-card {
  min-width: 0;
}

.chart-title {
  font-weight: 600;
  color: var(--ja-text-primary);
}

.chart-box {
  width: 100%;
  height: 240px;
}

.chart-empty {
  width: 100%;
  /* 空态压缩高度（2026-11-30 布局降噪）：与排行卡空态视觉对齐，不占大块屏 */
  height: 120px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--ja-text-secondary);
  font-size: 13px;
}

@media (max-width: 1000px) {
  .chart-pair {
    grid-template-columns: 1fr;
  }
}
</style>
