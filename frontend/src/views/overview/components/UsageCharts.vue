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
import type { TeamUsageVO } from '@/api/billing'

const props = defineProps<{
  cur: TeamUsageVO | null
}>()

const router = useRouter()
const { t } = useI18n()
const { chartTheme } = useChartTheme()

const barRef = ref<HTMLElement | null>(null)
const pieRef = ref<HTMLElement | null>(null)
let barChart: ECharts | null = null
let pieChart: ECharts | null = null

/** 无用量时不渲染空白轴线/空心环，改显示空态文案（零样本 ≠ 全零分布） */
const hasUsage = computed<boolean>(() =>
  (props.cur?.requestCount ?? 0) > 0 ||
  (props.cur?.byVirtualModel || []).some((r) => (Number(r.totalTokens) || 0) > 0)
)

/** 大数缩写（与 TeamUsageView 的 formatCompact 同口径） */
function formatCompact(value?: number): string {
  const n = Number(value) || 0
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)}M`
  if (n >= 1_000) return `${(n / 1_000).toFixed(1)}K`
  return n.toLocaleString('zh-CN')
}

/** 容器 0 尺寸守卫 */
const chartSized = (el: HTMLElement, render: () => void, tries = 0): void => {
  if (el.clientWidth > 0 && el.clientHeight > 0) {
    render()
    return
  }
  if (tries < 5) requestAnimationFrame(() => chartSized(el, render, tries + 1))
}

function renderCharts() {
  if (!hasUsage.value) return
  const c = chartTheme.value
  // 横条图：虚拟模型 Top5（按 totalTokens）
  if (barRef.value) {
    chartSized(barRef.value, () => {
      if (!barChart) barChart = echarts.init(barRef.value!)
      const rows = (props.cur?.byVirtualModel || [])
        .slice()
        .sort((a, b) => (Number(b.totalTokens) || 0) - (Number(a.totalTokens) || 0))
        .slice(0, 5)
        .reverse()
      const option: EChartsOption = {
        tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
        grid: { left: 8, right: 60, top: 8, bottom: 8, containLabel: true },
        xAxis: { type: 'value', axisLabel: { color: c.textColor, formatter: (v: number) => formatCompact(v) } },
        yAxis: {
          type: 'category',
          data: rows.map((r) => r.label || r.virtualModel),
          axisLabel: { color: c.textColor }
        },
        series: [{
          type: 'bar',
          data: rows.map((r) => Number(r.totalTokens) || 0),
          itemStyle: { color: c.primary },
          label: {
            show: true,
            position: 'right',
            color: c.textColor,
            formatter: (p: any) => formatCompact(p.value)
          }
        }]
      }
      barChart!.setOption(option, true)
    })
  }
  // 饼图：按用途类型分布（totalTokens）
  if (pieRef.value) {
    chartSized(pieRef.value, () => {
      if (!pieChart) pieChart = echarts.init(pieRef.value!)
      const rows = (props.cur?.byServiceType || [])
        .filter((r) => (Number(r.totalTokens) || 0) > 0)
        .map((r) => ({ name: r.label || r.serviceType, value: Number(r.totalTokens) || 0 }))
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
  barChart?.resize()
  pieChart?.resize()
}

onMounted(() => {
  renderCharts()
  window.addEventListener('resize', onResize)
})

watch(() => props.cur, renderCharts)
watch(chartTheme, renderCharts)

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  barChart?.dispose()
  pieChart?.dispose()
  barChart = null
  pieChart = null
})

function goTeam() {
  router.push('/team')
}
</script>

<template>
  <div class="usage-charts" @click="goTeam">
    <el-card class="chart-card" shadow="never">
      <template #header><span class="chart-title">{{ t('overview.usage.topModels') }}</span></template>
      <div v-if="hasUsage" ref="barRef" class="chart-box" />
      <div v-else class="chart-empty">{{ t('overview.usage.noUsage') }}</div>
    </el-card>
    <el-card class="chart-card" shadow="never">
      <template #header><span class="chart-title">{{ t('overview.usage.byType') }}</span></template>
      <div v-if="hasUsage" ref="pieRef" class="chart-box" />
      <div v-else class="chart-empty">{{ t('overview.usage.noUsage') }}</div>
    </el-card>
  </div>
</template>

<style scoped>
.usage-charts {
  display: grid;
  grid-template-columns: 3fr 2fr;
  gap: 16px;
  cursor: pointer;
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
  height: 260px;
}

.chart-empty {
  width: 100%;
  height: 260px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--ja-text-secondary);
  font-size: 13px;
}

@media (max-width: 1000px) {
  .usage-charts {
    grid-template-columns: 1fr;
  }
}
</style>
