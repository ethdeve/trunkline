<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { fetchOverviewHead, fetchServiceStatus, fetchDashboardMetrics, type OverviewHeadData, type ServiceStatusData, type DashboardMetrics } from '@/api/overview'
import { useOverviewTodo } from './composables/useOverviewTodo'
import HeaderCards from './components/HeaderCards.vue'
import ServiceStatusBar from './components/ServiceStatusBar.vue'
import TodoPanel from './components/TodoPanel.vue'
import UsageCharts from './components/UsageCharts.vue'
import TechMetricsPanel from './components/TechMetricsPanel.vue'

const loading = ref(true)
const metrics = ref<DashboardMetrics | null>(null)
const head = ref<OverviewHeadData>({ cur: null, prev: null })
const status = ref<ServiceStatusData>({
  stats: null,
  exceptions: null,
  health: null,
  providers: null,
  quotaStatus: null
})

const { todos, load: loadTodo } = useOverviewTodo(
  computed(() => head.value.cur),
  computed(() => status.value.quotaStatus)
)

async function load() {
  loading.value = true
  try {
    // 两批取数彼此独立降级，任一批失败不影响另一批
    const [headData, statusData] = await Promise.all([
      fetchOverviewHead(),
      fetchServiceStatus()
    ])
    head.value = headData
    status.value = statusData
    // 待办依赖 head/status 的结果（密钥 + 账本开关），在其之后单独加载
    await loadTodo()
    // 技术指标折叠区独立降级，失败只显示「暂不可用」
    metrics.value = await fetchDashboardMetrics()
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <div v-loading="loading" class="overview-page">
    <!-- 区块 A：本月四卡（调用 / 成功率 / Token / 活跃成员） -->
    <HeaderCards :cur="head.cur" :prev="head.prev" />

    <!-- 区块 B：六项状态条（网关 / 厂商 / 模型 / 熔断 / 异常 / 账本） -->
    <ServiceStatusBar :data="status" />

    <!-- 区块 C：待办清单（密钥到期 / 未用 / 额度预警 / 失败调用 / 部门空档） -->
    <TodoPanel :todos="todos" />

    <!-- 区块 D：用量速览（虚拟模型 Top5 横条 + 用途类型饼图） -->
    <UsageCharts :cur="head.cur" />

    <!-- 区块 E：技术指标折叠区（一般不用看） -->
    <TechMetricsPanel :metrics="metrics" />
  </div>
</template>

<style scoped>
.overview-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-height: 300px;
}
</style>
