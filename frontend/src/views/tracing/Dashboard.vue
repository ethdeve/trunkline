<template>
  <PageSkeleton>
    <template #title>
      <h2>{{ t('tracing.dashboard.title') }}</h2>
      <el-tag :type="tracingEnabled ? 'success' : 'danger'" size="small">
        {{ tracingEnabled ? t('tracing.dashboard.enabledTag') : t('tracing.dashboard.disabledTag') }}
      </el-tag>
    </template>

    <template #actions>
      <el-date-picker
        v-model="timeRange"
        type="datetimerange"
        :range-separator="t('tracing.dashboard.timeRangeTo')"
        :start-placeholder="t('tracing.dashboard.startTimePlaceholder')"
        :end-placeholder="t('tracing.dashboard.endTimePlaceholder')"
        format="YYYY-MM-DD HH:mm:ss"
        value-format="YYYY-MM-DD HH:mm:ss"
        :shortcuts="timeShortcuts"
        @change="handleTimeRangeChange"
      />
      <el-button type="primary" @click="handleRefresh" :loading="refreshing">
        <el-icon><Refresh /></el-icon>
        {{ t('tracing.dashboard.refresh') }}
      </el-button>
      <el-button @click="goToHistory">
        <el-icon><Search /></el-icon>
        {{ t('tracing.dashboard.searchTraces') }}
      </el-button>
      <el-button @click="goToManagement">
        <el-icon><Setting /></el-icon>
        {{ t('tracing.dashboard.config') }}
      </el-button>
    </template>

    <template #stats>
      <!-- 关键指标卡片 -->
      <el-row :gutter="16" class="metrics-row">
        <el-col :xs="24" :sm="12" :md="6">
          <el-card class="metric-card" shadow="hover">
            <div class="metric-content">
              <div class="metric-icon primary">
                <el-icon><DataLine /></el-icon>
              </div>
              <div class="metric-info">
                <div class="metric-value">{{ formatNumber(stats.totalTraces) }}</div>
                <div class="metric-label">{{ t('tracing.dashboard.totalTraces') }}</div>
              </div>
            </div>
            <div class="metric-trend" v-if="trendData.totalTracesTrend">
              <span :class="trendData.totalTracesTrend >= 0 ? 'up' : 'down'">
                {{ trendData.totalTracesTrend >= 0 ? '+' : '' }}{{ trendData.totalTracesTrend }}%
              </span>
              {{ t('tracing.dashboard.vsPreviousPeriod') }}
            </div>
          </el-card>
        </el-col>
        <el-col :xs="24" :sm="12" :md="6">
          <el-card class="metric-card metric-card--clickable" shadow="hover" @click="openErrorTraces">
            <div class="metric-content">
              <div class="metric-icon danger">
                <el-icon><Warning /></el-icon>
              </div>
              <div class="metric-info">
                <div class="metric-value">{{ formatNumber(stats.errorTraces) }}</div>
                <div class="metric-label">{{ t('tracing.dashboard.errorTraces') }}</div>
              </div>
            </div>
            <div class="metric-trend" v-if="trendData.errorTrend">
              <span :class="trendData.errorTrend <= 0 ? 'up' : 'down'">
                {{ trendData.errorTrend >= 0 ? '+' : '' }}{{ trendData.errorTrend }}%
              </span>
              {{ t('tracing.dashboard.vsPreviousPeriod') }}
            </div>
          </el-card>
        </el-col>
        <el-col :xs="24" :sm="12" :md="6">
          <el-card class="metric-card" shadow="hover">
            <div class="metric-content">
              <div class="metric-icon success">
                <el-icon><Timer /></el-icon>
              </div>
              <div class="metric-info">
                <div class="metric-value">{{ stats.avgDuration }}<span class="unit">ms</span></div>
                <div class="metric-label">{{ t('tracing.dashboard.avgLatency') }}</div>
              </div>
            </div>
            <div class="metric-trend" v-if="trendData.avgDurationTrend">
              <span :class="trendData.avgDurationTrend <= 0 ? 'up' : 'down'">
                {{ trendData.avgDurationTrend >= 0 ? '+' : '' }}{{ trendData.avgDurationTrend }}%
              </span>
              {{ t('tracing.dashboard.vsPreviousPeriod') }}
            </div>
          </el-card>
        </el-col>
        <el-col :xs="24" :sm="12" :md="6">
          <el-card class="metric-card" shadow="hover">
            <div class="metric-content">
              <div class="metric-icon warning">
                <el-icon><PieChart /></el-icon>
              </div>
              <div class="metric-info">
                <div class="metric-value">{{ stats.samplingRate }}<span class="unit">%</span></div>
                <div class="metric-label">
                  {{ t('tracing.dashboard.samplingRate') }}
                  <TermHelp term="samplingRate" />
                </div>
              </div>
            </div>
          </el-card>
        </el-col>
      </el-row>
    </template>

    <!-- Tab 区域 -->
    <el-card class="tab-card">
      <el-tabs v-model="activeTab" @tab-change="handleTabChange">
        <el-tab-pane :label="t('tracing.dashboard.tabs.overview')" name="overview">
          <el-row :gutter="16">
            <el-col :xs="24" :lg="12">
              <div class="chart-wrapper">
                <div class="chart-header">
                  <h4>{{ t('tracing.dashboard.chart.traceVolume') }}</h4>
                  <span class="chart-granularity-hint">{{ t('tracing.dashboard.chart.hourlyGranularity') }}</span>
                </div>
                <div ref="traceTrendChart" class="chart-container"></div>
              </div>
            </el-col>
            <el-col :xs="24" :lg="12">
              <div class="chart-wrapper">
                <div class="chart-header">
                  <h4>{{ t('tracing.dashboard.chart.latencyDistribution') }}</h4>
                </div>
                <div ref="latencyDistributionChart" class="chart-container"></div>
              </div>
            </el-col>
          </el-row>

          <!-- 服务统计表格 -->
          <div class="service-stats-section">
            <div class="section-header">
              <h4>{{ t('tracing.dashboard.serviceStatistics') }}</h4>
              <el-button text type="primary" @click="goToHistory">{{ t('tracing.dashboard.viewAll') }}</el-button>
            </div>
            <el-table
              ref="serviceStatsTableRef"
              :data="serviceStats"
              :max-height="serviceStatsMaxHeight"
              v-loading="loading"
              style="width: 100%"
              :row-class-name="getRowClassName"
              @row-click="handleServiceRowClick"
            >
              <el-table-column prop="name" :label="t('tracing.dashboard.columns.serviceName')" min-width="150">
                <template #default="{ row }">
                  <div class="service-name">
                    <el-icon :size="16"><Monitor /></el-icon>
                    <span>{{ row.name }}</span>
                  </div>
                </template>
              </el-table-column>
              <el-table-column prop="traces" :label="t('tracing.dashboard.columns.traces')" width="100" sortable>
                <template #default="{ row }">
                  <el-tag size="small">{{ formatNumber(row.traces) }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="avgDuration" :label="t('tracing.dashboard.avgLatency')" width="120" sortable>
                <template #default="{ row }">
                  <span :class="getLatencyClass(row.avgDuration)">{{ row.avgDuration }}ms</span>
                </template>
              </el-table-column>
              <el-table-column prop="p95Duration" :label="t('tracing.dashboard.columns.p95Latency')" width="120" sortable>
                <template #default="{ row }">
                  <span :class="getLatencyClass(row.p95Duration)">{{ row.p95Duration }}ms</span>
                </template>
              </el-table-column>
              <el-table-column prop="errors" :label="t('tracing.dashboard.columns.errors')" width="100" sortable>
                <template #default="{ row }">
                  <span :class="{ 'text-danger': row.errors > 0 }">{{ row.errors }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="errorRate" :label="t('tracing.dashboard.columns.errorRate')" width="100" sortable>
                <template #default="{ row }">
                  <el-progress
                    :percentage="row.errorRate"
                    :status="row.errorRate > 5 ? 'exception' : 'success'"
                    :stroke-width="8"
                    :show-text="false"
                  />
                  <span class="error-rate-text" :class="{ 'text-danger': row.errorRate > 5 }">
                    {{ row.errorRate }}%
                  </span>
                </template>
              </el-table-column>
              <el-table-column :label="t('tracing.dashboard.columns.status')" width="80" fixed="right">
                <template #default="{ row }">
                  <el-tooltip :content="getServiceStatusTooltip(row)" placement="top">
                    <el-icon :size="18" :color="getServiceStatusColor(row)">
                      <component :is="getServiceStatusIcon(row)" />
                    </el-icon>
                  </el-tooltip>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </el-tab-pane>

        <el-tab-pane :label="t('tracing.dashboard.tabs.latency')" name="latency">
          <el-row :gutter="16">
            <el-col :xs="24" :lg="12">
              <div class="chart-wrapper">
                <div class="chart-header">
                  <h4>{{ t('tracing.dashboard.chart.p95P99LatencyTrend') }}</h4>
                </div>
                <div ref="latencyTrendChart" class="chart-container"></div>
              </div>
            </el-col>
            <el-col :xs="24" :lg="12">
              <div class="chart-wrapper">
                <div class="chart-header">
                  <h4>{{ t('tracing.dashboard.chart.slowestTraces') }}</h4>
                  <el-button text type="primary" @click="goToHistory">{{ t('tracing.dashboard.viewAll') }}</el-button>
                </div>
                <el-table :data="slowTraces" style="width: 100%" size="small" max-height="300">
                  <el-table-column prop="operationName" :label="t('tracing.dashboard.columns.operation')" show-overflow-tooltip />
                  <el-table-column prop="duration" :label="t('tracing.dashboard.columns.duration')" width="100">
                    <template #default="{ row }">
                      <span class="text-danger">{{ Math.round(row.duration) }}ms</span>
                    </template>
                  </el-table-column>
                  <el-table-column :label="t('tracing.dashboard.columns.action')" width="80">
                    <template #default="{ row }">
                      <el-button text type="primary" size="small" @click="viewTraceDetail(row)">
                        {{ t('tracing.dashboard.viewDetail') }}
                      </el-button>
                    </template>
                  </el-table-column>
                </el-table>
              </div>
            </el-col>
          </el-row>
        </el-tab-pane>

        <el-tab-pane :label="t('tracing.dashboard.tabs.error')" name="error">
          <el-row :gutter="16">
            <el-col :xs="24" :lg="12">
              <div class="chart-wrapper">
                <div class="chart-header">
                  <h4>{{ t('tracing.dashboard.chart.errorRateTrend') }}</h4>
                </div>
                <div ref="errorTrendChart" class="chart-container"></div>
              </div>
            </el-col>
            <el-col :xs="24" :lg="12">
              <div class="chart-wrapper">
                <div class="chart-header">
                  <h4>{{ t('tracing.dashboard.chart.commonErrors') }}</h4>
                </div>
                <el-table :data="commonErrors" style="width: 100%" size="small" max-height="300">
                  <el-table-column prop="errorType" :label="t('tracing.dashboard.columns.errorType')" width="150">
                    <template #default="{ row }">
                      <el-tag type="danger" size="small">{{ row.errorType || 'Unknown' }}</el-tag>
                    </template>
                  </el-table-column>
                  <el-table-column prop="count" :label="t('tracing.dashboard.columns.count')" width="80">
                    <template #default="{ row }">
                      <span class="text-danger">{{ row.count }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column prop="service" :label="t('tracing.dashboard.columns.service')" show-overflow-tooltip />
                </el-table>
              </div>
            </el-col>
          </el-row>
        </el-tab-pane>

        <el-tab-pane :label="t('tracing.dashboard.tabs.throughput')" name="throughput">
          <el-row :gutter="16">
            <el-col :xs="24" :lg="12">
              <div class="chart-wrapper">
                <div class="chart-header">
                  <h4>{{ t('tracing.dashboard.chart.requestVolume') }}</h4>
                </div>
                <div ref="throughputChart" class="chart-container"></div>
              </div>
            </el-col>
            <el-col :xs="24" :lg="12">
              <div class="chart-wrapper">
                <div class="chart-header">
                  <h4>{{ t('tracing.dashboard.chart.serviceThroughput') }}</h4>
                </div>
                <div ref="throughputDistChart" class="chart-container"></div>
              </div>
            </el-col>
          </el-row>
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </PageSkeleton>

  <!-- 错误追踪下钻弹窗：与「错误追踪」统计卡同源同口径（hasError=true） -->
  <el-dialog
    v-model="errorDialogVisible"
    :title="`${t('tracing.dashboard.errorTraces')} · ${t('tracing.dashboard.errorDialog.title')}`"
    width="860px"
  >
    <el-table :data="errorList" v-loading="errorLoading" empty-text=" ">
      <el-table-column :label="t('tracing.dashboard.errorDialog.time')" width="170">
        <template #default="{ row }">{{ formatDateTime(row.startTime) }}</template>
      </el-table-column>
      <el-table-column prop="traceId" label="Trace ID" width="150" show-overflow-tooltip />
      <el-table-column prop="serviceName" :label="t('tracing.dashboard.columns.service')" min-width="120" show-overflow-tooltip />
      <el-table-column prop="operationName" :label="t('tracing.dashboard.columns.operation')" min-width="160" show-overflow-tooltip />
      <el-table-column prop="apiPath" :label="t('tracing.dashboard.errorDialog.apiPath')" min-width="180" show-overflow-tooltip />
      <el-table-column :label="t('tracing.dashboard.columns.duration')" width="100">
        <template #default="{ row }">{{ Math.round(row.duration || 0) }} ms</template>
      </el-table-column>
      <el-table-column :label="t('tracing.dashboard.columns.action')" width="80" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" @click.stop="viewErrorTrace(row)">
            {{ t('tracing.dashboard.viewDetail') }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-if="errorTotal > ERROR_PAGE_SIZE"
      class="error-dialog-pagination"
      layout="prev, pager, next"
      :total="errorTotal"
      :page-size="ERROR_PAGE_SIZE"
      :current-page="errorPage"
      @current-change="handleErrorCodePageChange"
    />
  </el-dialog>

  <!-- 追踪详情抽屉 -->
  <el-drawer
    v-model="traceDetailVisible"
    :title="t('tracing.dashboard.drawerTitle')"
    direction="rtl"
    size="60%"
  >
    <TraceDetail v-if="selectedTrace" :trace-id="selectedTrace.traceId" />
  </el-drawer>
</template>

<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount, nextTick, watch as _watch, computed } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import echarts from '@/utils/echarts'
import { ElMessage } from 'element-plus'
import {
  DataLine, Warning, Timer, PieChart, Refresh, Search, Setting, Monitor,
  CircleCheckFilled, WarningFilled, CircleCloseFilled
} from '@element-plus/icons-vue'
import {
  getTracingOverview,
  getTracingStats as _getTracingStats,
  getServiceStats,
  getTracingStatus,
  getLatencyAnalysis,
  getErrorAnalysis,
  getThroughputAnalysis,
  getRecentTraces,
  searchTraces
} from '@/api/tracing'
import TraceDetail from './components/TraceDetail.vue'
import PageSkeleton from '@/components/PageSkeleton.vue'
import TermHelp from '@/components/common/TermHelp.vue'
import { useChartTheme } from '@/composables/useChartTheme'
import { useChartAutoRefresh } from '@/composables/useChartAutoRefresh'
import { useTableMaxHeight } from '@/composables/useTableMaxHeight'
import { formatNumber as formatNumberBase } from '@/utils/format'

const { getChartTheme } = useChartTheme()
const { t } = useI18n()

const router = useRouter()

// 状态
const loading = ref(false)
const refreshing = ref(false)
const activeTab = ref('overview')
const timeRange = ref([])
const tracingEnabled = ref(true)

// 统计数据
const stats = ref({
  totalTraces: 0,
  errorTraces: 0,
  avgDuration: 0,
  samplingRate: 0
})

const trendData = ref({
  totalTracesTrend: 0,
  errorTrend: 0,
  avgDurationTrend: 0
})

const serviceStats = ref<any[]>([])
const serviceStatsTableRef = ref()
const { maxHeight: serviceStatsMaxHeight } = useTableMaxHeight(serviceStatsTableRef)
const slowTraces = ref<any[]>([])
const commonErrors = ref<any[]>([])

// 趋势图数据源（来自 /tracing/query/performance/*；缺失时渲染空图，不使用占位数据）
const latencyAnalysis = ref<any>(null)
const errorAnalysis = ref<any>(null)
const throughputAnalysis = ref<any>(null)

// 图表引用
const traceTrendChart = ref<HTMLElement | null>(null)
const latencyDistributionChart = ref<HTMLElement | null>(null)
const latencyTrendChart = ref<HTMLElement | null>(null)
const errorTrendChart = ref<HTMLElement | null>(null)
const throughputChart = ref<HTMLElement | null>(null)
const throughputDistChart = ref<HTMLElement | null>(null)

let traceTrendEcharts: echarts.ECharts | null = null
let latencyDistEcharts: echarts.ECharts | null = null
let latencyTrendEcharts: echarts.ECharts | null = null
let errorTrendEcharts: echarts.ECharts | null = null
let throughputEcharts: echarts.ECharts | null = null
let throughputDistEcharts: echarts.ECharts | null = null

// 追踪详情
const traceDetailVisible = ref(false)
const selectedTrace = ref<any>(null)

// 时间快捷选项
const timeShortcuts = computed(() => [
  {
    text: t('tracing.dashboard.shortcuts.last1h'),
    value: () => {
      const end = new Date()
      const start = new Date()
      start.setTime(start.getTime() - 3600 * 1000)
      return [start, end]
    }
  },
  {
    text: t('tracing.dashboard.shortcuts.last6h'),
    value: () => {
      const end = new Date()
      const start = new Date()
      start.setTime(start.getTime() - 3600 * 1000 * 6)
      return [start, end]
    }
  },
  {
    text: t('tracing.dashboard.shortcuts.today'),
    value: () => {
      const end = new Date()
      const start = new Date()
      start.setHours(0, 0, 0, 0)
      return [start, end]
    }
  }
])

// 统一时间窗口：选择器有值用选择器，否则默认最近 24 小时（与小时粒度趋势图对应）。
// 概览统计与三个分析接口共用同一窗口，保证「错误追踪统计」与趋势图口径一致。
const resolveWindow = () => {
  const range: any[] = (timeRange.value as any[]) || []
  const end = range[1] ? new Date(range[1]).getTime() : Date.now()
  const start = range[0] ? new Date(range[0]).getTime() : end - 24 * 3600 * 1000
  return { startTime: start, endTime: end }
}

// 加载数据
const loadAllData = async () => {
  loading.value = true
  try {
    await Promise.all([
      loadOverviewData(),
      loadServiceStats(),
      loadTracingStatus(),
      loadLatencyAnalysis(),
      loadErrorAnalysis(),
      loadThroughputAnalysis(),
      loadSlowTraces()
    ])
    await nextTick()
    initCharts()
    // 趋势图数据可能晚于页签切换到达，这里补一次重绘（未创建的图表会被跳过）
    rebuildAll()
  } catch (error) {
    console.error('加载数据失败:', error)
    ElMessage.warning(t('tracing.dashboard.messages.loadFailed'))
  } finally {
    loading.value = false
  }
}

const loadOverviewData = async () => {
  try {
    const response = await getTracingOverview(resolveWindow())
    const data = response.data?.data || response.data || response
    if (data) {
      stats.value = {
        totalTraces: data.totalTraces || 0,
        errorTraces: data.errorTraces || 0,
        avgDuration: Math.round(data.avgDuration || 0),
        samplingRate: Math.round((data.samplingRate || 0) * 100)
      }
    }
  } catch (error) {
    console.error('加载概览数据失败:', error)
  }
}

const loadServiceStats = async () => {
  try {
    const response = await getServiceStats()
    const data = response.data?.data || response.data || response
    if (Array.isArray(data)) {
      serviceStats.value = data
    }
  } catch (error) {
    console.error('加载服务统计失败:', error)
    serviceStats.value = []
  }
}

const loadTracingStatus = async () => {
  try {
    const response = await getTracingStatus()
    const data = response.data?.data || response.data || response
    if (data) {
      tracingEnabled.value = data.enabled !== false
    }
  } catch (error) {
    console.error('加载追踪状态失败:', error)
  }
}

// 初始化图表
const initCharts = () => {
  // 追踪趋势图表
  if (traceTrendChart.value) {
    traceTrendEcharts = echarts.init(traceTrendChart.value)
    traceTrendEcharts.setOption(getTraceTrendOption())
  }

  // 延迟分布图表
  if (latencyDistributionChart.value) {
    latencyDistEcharts = echarts.init(latencyDistributionChart.value)
    latencyDistEcharts.setOption(getLatencyDistributionOption())
  }
}

// 图表配置
// 追踪趋势：数据来自 /tracing/query/performance/throughput（每小时 requestCount）
// 与 /tracing/query/performance/errors（每小时 errorCount），两者共用同一组小时桶。
// 后端目前只提供小时粒度时序，无 5m/1d 桶（原 5m/1d 切换按钮已移除）。
const getTraceTrendOption = () => {
  const { primary, danger } = getChartTheme()
  const qpsPoints: any[] = throughputAnalysis.value?.qpsTrend || []
  const errorPoints: any[] = errorAnalysis.value?.errorTrend || []
  const labels = qpsPoints.length > 0
    ? qpsPoints.map(p => p.hour)
    : errorPoints.map(p => p.hour)
  return {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross' }
    },
    legend: {
      data: [t('tracing.dashboard.columns.traces'), t('tracing.dashboard.columns.errors')],
      bottom: 0
    },
    grid: {
      left: '3%',
      right: '4%',
      bottom: '15%',
      top: '10%',
      containLabel: true
    },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: labels.length > 0 ? labels : generateTimeLabels()
    },
    yAxis: {
      type: 'value'
    },
    series: [
      {
        name: t('tracing.dashboard.columns.traces'),
        type: 'line',
        smooth: true,
        areaStyle: { opacity: 0.3 },
        itemStyle: { color: primary },
        data: qpsPoints.map(p => p.requestCount ?? 0)
      },
      {
        name: t('tracing.dashboard.columns.errors'),
        type: 'line',
        smooth: true,
        itemStyle: { color: danger },
        data: errorPoints.map(p => p.errorCount ?? 0)
      }
    ]
  }
}

// 延迟趋势（P95/P99）——数据来自 /tracing/query/performance/latency
// 后端返回 trend 为数组：[{ hour, p50, p95, p99, avg, timestamp }]
const getLatencyTrendOption = () => {
  const { primary, warning } = getChartTheme()
  const points: any[] = latencyAnalysis.value?.trend || []
  return {
    tooltip: { trigger: 'axis', axisPointer: { type: 'cross' } },
    legend: {
      data: [t('tracing.dashboard.columns.p95Latency'), t('tracing.dashboard.columns.p99Latency')],
      bottom: 0
    },
    grid: { left: '3%', right: '4%', bottom: '15%', top: '10%', containLabel: true },
    xAxis: { type: 'category', boundaryGap: false, data: points.map(p => p.hour) },
    yAxis: { type: 'value' },
    series: [
      {
        name: t('tracing.dashboard.columns.p95Latency'),
        type: 'line',
        smooth: true,
        itemStyle: { color: primary },
        data: points.map(p => p.p95 ?? 0)
      },
      {
        name: t('tracing.dashboard.columns.p99Latency'),
        type: 'line',
        smooth: true,
        itemStyle: { color: warning },
        data: points.map(p => p.p99 ?? 0)
      }
    ]
  }
}

// 错误率趋势——数据来自 /tracing/query/performance/errors
// 后端返回 errorTrend 为数组：[{ hour, errorRate, errorCount, timestamp }]
const getErrorTrendOption = () => {
  const { danger } = getChartTheme()
  const points: any[] = errorAnalysis.value?.errorTrend || []
  return {
    tooltip: { trigger: 'axis', axisPointer: { type: 'cross' } },
    legend: { data: [t('tracing.dashboard.columns.errorRate')], bottom: 0 },
    grid: { left: '3%', right: '4%', bottom: '15%', top: '10%', containLabel: true },
    xAxis: { type: 'category', boundaryGap: false, data: points.map(p => p.hour) },
    yAxis: { type: 'value' },
    series: [
      {
        name: t('tracing.dashboard.columns.errorRate'),
        type: 'line',
        smooth: true,
        itemStyle: { color: danger },
        data: points.map(p => p.errorRate ?? 0)
      }
    ]
  }
}

// 请求量趋势——数据来自 /tracing/query/performance/throughput
// 后端返回 qpsTrend 为数组：[{ hour, qps, requestCount, timestamp }]
const getThroughputTrendOption = () => {
  const { primary } = getChartTheme()
  const points: any[] = throughputAnalysis.value?.qpsTrend || []
  return {
    tooltip: { trigger: 'axis', axisPointer: { type: 'cross' } },
    legend: { data: [t('tracing.dashboard.columns.requests')], bottom: 0 },
    grid: { left: '3%', right: '4%', bottom: '15%', top: '10%', containLabel: true },
    xAxis: { type: 'category', boundaryGap: false, data: points.map(p => p.hour) },
    yAxis: { type: 'value' },
    series: [
      {
        name: t('tracing.dashboard.columns.requests'),
        type: 'line',
        smooth: true,
        areaStyle: { opacity: 0.3 },
        itemStyle: { color: primary },
        data: points.map(p => p.qps ?? 0)
      }
    ]
  }
}

// 各服务调用量分布——数据来自 /tracing/query/performance/throughput
// 后端返回 requestDistribution 为数组：[{ service, totalRequests, requestsPerSecond }]
const getThroughputDistOption = () => {
  const { primary } = getChartTheme()
  const points: any[] = throughputAnalysis.value?.requestDistribution || []
  return {
    tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
    grid: { left: '3%', right: '4%', bottom: '15%', top: '10%', containLabel: true },
    xAxis: {
      type: 'category',
      data: points.length > 0 ? points.map(p => p.service) : [t('tracing.dashboard.chart.noData')],
      axisLabel: { rotate: 30 }
    },
    yAxis: { type: 'value' },
    series: [
      {
        name: t('tracing.dashboard.columns.requests'),
        type: 'bar',
        itemStyle: { color: primary },
        data: points.map(p => p.totalRequests ?? 0)
      }
    ]
  }
}

// 三个趋势图的数据加载（接口失败或返回空时保持空序列，不填充占位数据）
const loadLatencyAnalysis = async () => {
  try {
    const response = await getLatencyAnalysis(resolveWindow())
    latencyAnalysis.value = response.data?.data || response.data || response || null
  } catch (error) {
    console.error('加载延迟分析失败:', error)
    latencyAnalysis.value = null
  }
}

const loadErrorAnalysis = async () => {
  try {
    const response = await getErrorAnalysis(resolveWindow())
    errorAnalysis.value = response.data?.data || response.data || response || null
  } catch (error) {
    console.error('加载错误分析失败:', error)
    errorAnalysis.value = null
  }
}

const loadThroughputAnalysis = async () => {
  try {
    const response = await getThroughputAnalysis(resolveWindow())
    throughputAnalysis.value = response.data?.data || response.data || response || null
  } catch (error) {
    console.error('加载吞吐量分析失败:', error)
    throughputAnalysis.value = null
  }
}

// 最慢的追踪——后端无专用接口，从最近追踪里按时长倒序取前 10
const loadSlowTraces = async () => {
  try {
    const response = await getRecentTraces(50)
    const traces = response.data?.data || response.data || []
    slowTraces.value = [...traces]
      .sort((a: any, b: any) => (b.duration || 0) - (a.duration || 0))
      .slice(0, 10)
  } catch (error) {
    console.error('加载最慢追踪失败:', error)
    slowTraces.value = []
  }
}

const getLatencyDistributionOption = () => {
  const { primary, warning } = getChartTheme()
  const services = serviceStats.value.map(s => s.name)
  const avgDurations = serviceStats.value.map(s => s.avgDuration || 0)
  const p95Durations = serviceStats.value.map(s => s.p95Duration || 0)

  return {
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' }
    },
    legend: {
      data: [t('tracing.dashboard.avgLatency'), t('tracing.dashboard.columns.p95Latency')],
      bottom: 0
    },
    grid: {
      left: '3%',
      right: '4%',
      bottom: '15%',
      top: '10%',
      containLabel: true
    },
    xAxis: {
      type: 'category',
      data: services.length > 0 ? services : [t('tracing.dashboard.chart.noData')],
      axisLabel: { rotate: 30 }
    },
    yAxis: {
      type: 'value',
      name: t('tracing.dashboard.chart.latencyUnit')
    },
    series: [
      {
        name: t('tracing.dashboard.avgLatency'),
        type: 'bar',
        itemStyle: { color: primary },
        data: avgDurations
      },
      {
        name: t('tracing.dashboard.columns.p95Latency'),
        type: 'bar',
        itemStyle: { color: warning },
        data: p95Durations
      }
    ]
  }
}

// 辅助函数
const generateTimeLabels = () => {
  const labels = []
  const now = new Date()
  for (let i = 11; i >= 0; i--) {
    const time = new Date(now.getTime() - i * 5 * 60 * 1000)
    labels.push(time.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' }))
  }
  return labels
}

const formatNumber = (num: number) => {
  if (num >= 10000) {
    return `${(num / 10000).toFixed(1)  }w`
  }
  return formatNumberBase(num)
}

const getLatencyClass = (duration: number) => {
  if (duration > 1000) return 'text-danger'
  if (duration > 500) return 'text-warning'
  return ''
}

const getRowClassName = ({ row }: { row: any }) => {
  if (row.errorRate > 5) return 'error-row'
  if (row.avgDuration > 1000) return 'slow-row'
  return ''
}

const getServiceStatusColor = (row: any) => {
  const { danger, warning, success } = getChartTheme()
  if (row.errorRate > 5) return danger
  if (row.avgDuration > 1000) return warning
  return success
}

const getServiceStatusIcon = (row: any) => {
  if (row.errorRate > 5) return CircleCloseFilled
  if (row.avgDuration > 1000) return WarningFilled
  return CircleCheckFilled
}

const getServiceStatusTooltip = (row: any) => {
  if (row.errorRate > 5) return t('tracing.dashboard.statusTooltip.highErrorRate')
  if (row.avgDuration > 1000) return t('tracing.dashboard.statusTooltip.highLatency')
  return t('tracing.dashboard.statusTooltip.healthy')
}

// 事件处理
const handleRefresh = async () => {
  refreshing.value = true
  try {
    await loadAllData()
    ElMessage.success(t('tracing.dashboard.messages.refreshed'))
  } finally {
    refreshing.value = false
  }
}

const handleTimeRangeChange = () => {
  loadAllData()
}

const handleTabChange = (tab: string) => {
  nextTick(() => {
    if (tab === 'latency' && latencyTrendChart.value) {
      latencyTrendEcharts = echarts.init(latencyTrendChart.value)
      latencyTrendEcharts.setOption(getLatencyTrendOption())
    } else if (tab === 'error' && errorTrendChart.value) {
      errorTrendEcharts = echarts.init(errorTrendChart.value)
      errorTrendEcharts.setOption(getErrorTrendOption())
    } else if (tab === 'throughput' && throughputChart.value) {
      throughputEcharts = echarts.init(throughputChart.value)
      throughputEcharts.setOption(getThroughputTrendOption())
    }
    // 同页签两张图，须分别独立判断（不能用 else-if，否则趋势图命中后分布图不初始化）
    if (tab === 'throughput' && throughputDistChart.value && !throughputDistEcharts) {
      throughputDistEcharts = echarts.init(throughputDistChart.value)
      throughputDistEcharts.setOption(getThroughputDistOption())
    }
  })
}

// tracing-search / tracing-management 命名路由已于 2026-11-06 治理移除（高级查询 tab 删除、
// 追踪管理收编进调用观测页权限折叠面板），push 死路由名会在控制台抛 TypeError。
// 管理入口 → 调用观测页 manage=1 深链展开权限折叠面板
const goToManagement = () => {
  router.push({ path: '/observability', query: { manage: '1' } })
}

// 服务行下钻：跳调用观测页「调用历史」tab（serviceName 过滤深链暂不支持，仅做页面跳转）
const handleServiceRowClick = (_row: any) => {
  router.push({ path: '/observability' })
}

// 「搜索追踪 / 查看全部」入口：跳调用观测页「调用历史」tab
const goToHistory = () => {
  router.push({ path: '/observability' })
}

// ===== 错误追踪下钻（口径与「错误追踪」统计卡同源：/tracing/query/search hasError=true）=====
const errorDialogVisible = ref(false)
const errorLoading = ref(false)
const errorList = ref<any[]>([])
const errorTotal = ref(0)
const errorPage = ref(1)
const ERROR_PAGE_SIZE = 20

const openErrorTraces = () => {
  errorDialogVisible.value = true
  errorPage.value = 1
  loadErrorTraces()
}

const loadErrorTraces = async () => {
  errorLoading.value = true
  try {
    // 与统计卡共用同一时间窗口与数据源，保证「点开的列表」和「卡片数字」一致
    const window = resolveWindow()
    const response = await searchTraces({
      hasError: true,
      startTime: window.startTime,
      endTime: window.endTime,
      page: errorPage.value,
      size: ERROR_PAGE_SIZE
    })
    const data = response.data?.data || response.data || {}
    errorList.value = Array.isArray(data.traces) ? data.traces : []
    errorTotal.value = Number(data.total) || 0
  } catch (error) {
    console.error('加载错误追踪列表失败:', error)
    errorList.value = []
    errorTotal.value = 0
  } finally {
    errorLoading.value = false
  }
}

const handleErrorCodePageChange = (page: number) => {
  errorPage.value = page
  loadErrorTraces()
}

const formatDateTime = (value: any) => {
  if (!value) return '-'
  const d = new Date(typeof value === 'number' ? value : String(value))
  return Number.isNaN(d.getTime()) ? String(value) : d.toLocaleString()
}

const viewErrorTrace = (row: any) => {
  selectedTrace.value = row
  traceDetailVisible.value = true
}

const viewTraceDetail = (trace: any) => {
  selectedTrace.value = trace
  traceDetailVisible.value = true
}

// 语言 / 主题切换后重绘所有已创建图表（纯重绘，无网络请求；未创建/隐藏页签图表自动跳过）
const rebuildAll = () => {
  if (traceTrendEcharts) traceTrendEcharts.setOption(getTraceTrendOption())
  if (latencyDistEcharts) latencyDistEcharts.setOption(getLatencyDistributionOption())
  if (latencyTrendEcharts) latencyTrendEcharts.setOption(getLatencyTrendOption())
  if (errorTrendEcharts) errorTrendEcharts.setOption(getErrorTrendOption())
  if (throughputEcharts) throughputEcharts.setOption(getThroughputTrendOption())
  if (throughputDistEcharts) throughputDistEcharts.setOption(getThroughputDistOption())
}

// 窗口大小变化处理
const handleResize = () => {
  if (traceTrendEcharts) traceTrendEcharts.resize()
  if (latencyDistEcharts) latencyDistEcharts.resize()
  if (latencyTrendEcharts) latencyTrendEcharts.resize()
  if (errorTrendEcharts) errorTrendEcharts.resize()
  if (throughputEcharts) throughputEcharts.resize()
  if (throughputDistEcharts) throughputDistEcharts.resize()
}

// 生命周期
onMounted(() => {
  window.addEventListener('resize', handleResize)
  useChartAutoRefresh(rebuildAll)
  loadAllData()
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  if (traceTrendEcharts) traceTrendEcharts.dispose()
  if (latencyDistEcharts) latencyDistEcharts.dispose()
  if (latencyTrendEcharts) latencyTrendEcharts.dispose()
  if (errorTrendEcharts) errorTrendEcharts.dispose()
  if (throughputEcharts) throughputEcharts.dispose()
  if (throughputDistEcharts) throughputDistEcharts.dispose()
})
</script>

<style scoped>
.metrics-row {
  margin-bottom: 16px;
}

.metric-card {
  height: 120px;
}
.metric-card--clickable {
  cursor: pointer;
}
.error-dialog-pagination {
  margin-top: 12px;
  justify-content: flex-end;
}

.metric-content {
  display: flex;
  align-items: center;
}

.metric-icon {
  width: 48px;
  height: 48px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-right: 16px;
  font-size: 24px;
}

.metric-icon.primary {
  background: linear-gradient(135deg, var(--ja-primary) 0%, var(--ja-primary-light-3) 100%);
  color: white;
}

.metric-icon.success {
  background: linear-gradient(135deg, var(--ja-success) 0%, var(--el-color-success-light-3) 100%);
  color: white;
}

.metric-icon.warning {
  background: linear-gradient(135deg, var(--ja-warning) 0%, var(--el-color-warning-light-3) 100%);
  color: white;
}

.metric-icon.danger {
  background: linear-gradient(135deg, var(--ja-danger) 0%, var(--el-color-danger-light-3) 100%);
  color: white;
}

.metric-value {
  font-size: 28px;
  font-weight: 600;
  color: var(--ja-text-primary);
}

.metric-value .unit {
  font-size: 14px;
  font-weight: normal;
  color: var(--ja-text-secondary);
  margin-left: 4px;
}

.metric-label {
  font-size: 14px;
  color: var(--ja-text-secondary);
  margin-top: 4px;
}

.metric-trend {
  font-size: 12px;
  color: var(--ja-text-secondary);
  margin-top: 8px;
}

.metric-trend .up {
  color: var(--ja-success);
}

.metric-trend .down {
  color: var(--ja-danger);
}

.tab-card {
  margin-bottom: 16px;
}

.chart-wrapper {
  padding: 16px;
}

.chart-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}

.chart-header h4 {
  margin: 0;
  font-size: 16px;
  color: var(--ja-text-primary);
}

.chart-granularity-hint {
  font-size: 12px;
  color: var(--ja-text-secondary);
}

.chart-container {
  height: 300px;
}

.service-stats-section {
  margin-top: 24px;
}

.section-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
}

.section-header h4 {
  margin: 0;
  font-size: 16px;
}

.service-name {
  display: flex;
  align-items: center;
  gap: 8px;
}

.error-rate-text {
  font-size: 12px;
  margin-top: 4px;
  display: block;
}

.text-danger {
  color: var(--ja-danger);
}

.text-warning {
  color: var(--ja-warning);
}

:deep(.error-row) {
  background-color: var(--ja-dashboard-error-row);
}

:deep(.slow-row) {
  background-color: var(--el-color-warning-light-9, #fdf6ec);
}
</style>
