<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
-->

<script setup lang="ts">
/**
 * OSS 告警中心（v0.3.0 V0-1 列表 / V0-2 状态闭环）
 *
 * 只读告警列表：数据源是 SECURITY_ALERT 审计行，服务端 cap=1000 + 客户端分页。
 * V0-2 增加确认 / 静默 / 解决三态操作，默认隐藏已处理，可勾选显示全量。
 */
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useI18n } from 'vue-i18n'
import PageSkeleton from '@/components/PageSkeleton.vue'
import { useTableMaxHeight } from '@/composables/useTableMaxHeight'
import {
  queryAlerts,
  markAlertState,
  type AlertItem,
  type AlertStateRequest
} from '@/api/monitoringAlert'

const { t } = useI18n()

// 表格内部竖向滚动（表头吸顶），不再把整页撑高出外层滚动条
const alertTableRef = ref()
const { maxHeight: tableMaxHeight } = useTableMaxHeight(alertTableRef)

const loading = ref(false)
const items = ref<AlertItem[]>([])
const total = ref(0)
const scanned = ref(0)
const truncated = ref(false)
const currentPage = ref(1)
const pageSize = ref(20)
const severity = ref('ALL')
const alertType = ref('')
const timeRange = ref<string[] | null>(null)
const includeHandled = ref(false)

const severityOptions = ['ALL', 'HIGH', 'WARNING', 'MEDIUM', 'LOW']

const severityLabel = (value: string) =>
  t(`settings.alerts.severity.${value || 'UNKNOWN'}`)
const severityTag = (value: string) =>
  value === 'HIGH' ? 'danger'
    : value === 'WARNING' || value === 'MEDIUM' ? 'warning'
      : 'info'
const statusLabel = (value: string) =>
  t(`settings.alerts.status.${value || 'OPEN'}`)
// 状态流转约束：OPEN 可确认；已确认/静默中不可再确认；RESOLVED 为终态不可再处理
const canAck = (row: AlertItem) => !row.status || row.status === 'OPEN'
const canMute = (row: AlertItem) => row.status !== 'RESOLVED' && row.status !== 'MUTED'
const canResolve = (row: AlertItem) => row.status !== 'RESOLVED'
// 配额告警 alertType 有可读映射；未知类型（含既有 4 类安全告警未登记时）回落原文
const alertTypeLabel = (value: string) => {
  if (!value) return '—'
  const key = `settings.alerts.alertTypes.${value}`
  const translated = t(key)
  return translated === key ? value : translated
}

async function load() {
  loading.value = true
  try {
    const params: Record<string, unknown> = {
      page: currentPage.value - 1,
      size: pageSize.value,
      severity: severity.value,
      alertType: alertType.value || 'ALL',
      includeHandled: includeHandled.value
    }
    if (timeRange.value?.length === 2) {
      params.startTime = timeRange.value[0]
      params.endTime = timeRange.value[1]
    }
    const response = await queryAlerts(params)
    if (!response?.success || !response.data) {
      ElMessage.error(response?.message || t('settings.alerts.loadFailed'))
      return
    }
    items.value = response.data.items
    total.value = response.data.totalElements
    scanned.value = response.data.scanned
    truncated.value = response.data.truncated
  } catch {
    ElMessage.error(t('settings.alerts.loadFailed'))
  } finally {
    loading.value = false
  }
}

function resetAndLoad() {
  currentPage.value = 1
  void load()
}

function handlePageChange(page: number) {
  currentPage.value = page
  void load()
}

function handleSizeChange(size: number) {
  pageSize.value = size
  resetAndLoad()
}

// ===== 状态操作 =====
const muteDialogVisible = ref(false)
const muteTarget = ref<AlertItem | null>(null)
const muteUntil = ref<string>('')
const submitting = ref(false)

async function applyState(item: AlertItem, payload: AlertStateRequest) {
  submitting.value = true
  try {
    const response = await markAlertState(item.eventId, payload)
    if (!response?.success) {
      ElMessage.error(response?.message || t('settings.alerts.markFailed'))
      return
    }
    ElMessage.success(t('settings.alerts.markSuccess'))
    await load()
  } catch {
    ElMessage.error(t('settings.alerts.markFailed'))
  } finally {
    submitting.value = false
  }
}

function acknowledge(item: AlertItem) {
  void applyState(item, { status: 'ACK' })
}

function resolve(item: AlertItem) {
  void applyState(item, { status: 'RESOLVED' })
}

function openMuteDialog(item: AlertItem) {
  muteTarget.value = item
  muteUntil.value = ''
  muteDialogVisible.value = true
}

function submitMute() {
  if (!muteTarget.value || !muteUntil.value) {
    ElMessage.warning(t('settings.alerts.muteUntilRequired'))
    return
  }
  void applyState(muteTarget.value, { status: 'MUTED', muteUntil: muteUntil.value })
      .finally(() => {
        muteDialogVisible.value = false
        muteTarget.value = null
      })
}

onMounted(() => void load())
</script>

<template>
  <PageSkeleton :title="t('settings.alerts.title')">
    <div class="alert-filters">
      <el-button size="small" :loading="loading" @click="resetAndLoad">
        {{ t('settings.alerts.refresh') }}
      </el-button>
      <el-select v-model="severity" size="small" @change="resetAndLoad">
        <el-option
          v-for="option in severityOptions"
          :key="option"
          :label="severityLabel(option)"
          :value="option"
        />
      </el-select>
      <el-input
        v-model="alertType"
        size="small"
        clearable
        :placeholder="t('settings.alerts.alertTypePlaceholder')"
        @keyup.enter="resetAndLoad"
        @clear="resetAndLoad"
      />
      <el-date-picker
        v-model="timeRange"
        type="datetimerange"
        size="small"
        value-format="YYYY-MM-DDTHH:mm:ss"
        :range-separator="t('settings.alerts.rangeSeparator')"
        :start-placeholder="t('settings.alerts.startPlaceholder')"
        :end-placeholder="t('settings.alerts.endPlaceholder')"
        @change="resetAndLoad"
      />
      <el-checkbox v-model="includeHandled" size="small" @change="resetAndLoad">
        {{ t('settings.alerts.showHandled') }}
      </el-checkbox>
    </div>

    <el-alert
      v-if="truncated"
      type="warning"
      :closable="false"
      show-icon
      class="alert-truncated"
      :title="t('settings.alerts.truncated', { scanned })"
    />

    <el-table ref="alertTableRef" :data="items" v-loading="loading" size="small" row-key="eventId" :max-height="tableMaxHeight">
      <el-table-column prop="timestamp" :label="t('settings.alerts.columns.time')" width="170" />
      <el-table-column :label="t('settings.alerts.columns.severity')" width="100">
        <template #default="{ row }">
          <el-tag :type="severityTag(row.severity)" size="small">
            {{ severityLabel(row.severity) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('settings.alerts.columns.type')" width="190">
        <template #default="{ row }">
          {{ alertTypeLabel(row.alertType) }}
        </template>
      </el-table-column>
      <el-table-column :label="t('settings.alerts.columns.detail')" min-width="280">
        <template #default="{ row }">
          <div class="alert-title">{{ row.title || '—' }}</div>
          <div class="alert-description">{{ row.description || '—' }}</div>
        </template>
      </el-table-column>
      <el-table-column prop="clientIp" :label="t('settings.alerts.columns.clientIp')" width="140" />
      <el-table-column prop="threshold" :label="t('settings.alerts.columns.threshold')" width="90" />
      <el-table-column :label="t('settings.alerts.columns.status')" width="100">
        <template #default="{ row }">
          <el-tag type="info" size="small" effect="plain">
            {{ statusLabel(row.status) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('settings.alerts.columns.actions')" width="180" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" :disabled="submitting || !canAck(row)"
            @click="acknowledge(row)">
            {{ t('settings.alerts.actions.ack') }}
          </el-button>
          <el-button link type="warning" size="small" :disabled="submitting || !canMute(row)"
            @click="openMuteDialog(row)">
            {{ t('settings.alerts.actions.mute') }}
          </el-button>
          <el-button link type="success" size="small" :disabled="submitting || !canResolve(row)"
            @click="resolve(row)">
            {{ t('settings.alerts.actions.resolve') }}
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty :description="t('settings.alerts.empty')" />
      </template>
    </el-table>

    <template #footer>
      <div class="alert-footer">
        <el-pagination
          background
          layout="total, sizes, prev, pager, next"
          :total="total"
          v-model:current-page="currentPage"
          v-model:page-size="pageSize"
          :page-sizes="[10, 20, 50, 100]"
          @current-change="handlePageChange"
          @size-change="handleSizeChange"
        />
      </div>
    </template>

    <el-dialog
      v-model="muteDialogVisible"
      :title="t('settings.alerts.actions.mute')"
      width="420px"
      :close-on-click-modal="false"
    >
      <div class="mute-hint">{{ t('settings.alerts.mutedUntilHint') }}</div>
      <div class="mute-field">
        <span class="mute-label">{{ t('settings.alerts.mutedUntil') }}</span>
        <el-date-picker
          v-model="muteUntil"
          type="datetime"
          size="small"
          value-format="YYYY-MM-DDTHH:mm:ss"
          :placeholder="t('settings.alerts.mutedUntil')"
        />
      </div>
      <template #footer>
        <el-button size="small" @click="muteDialogVisible = false">
          {{ t('settings.alerts.actions.cancel') }}
        </el-button>
        <el-button type="warning" size="small" :loading="submitting" @click="submitMute">
          {{ t('settings.alerts.actions.mute') }}
        </el-button>
      </template>
    </el-dialog>
  </PageSkeleton>
</template>

<style scoped>
.alert-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
/* 控件定宽紧凑排一行：el-select / el-input / datetimerange 默认宽度 100%，
   在 flex 容器里会各占满一行全换行；定宽 + wrap 兜底窄屏回折。 */
.alert-filters :deep(.el-select) {
  width: 110px;
  flex-shrink: 0;
}
.alert-filters :deep(.el-input) {
  width: 170px;
}
.alert-filters :deep(.el-date-editor.el-range-editor) {
  width: 330px;
  max-width: 100%;
  flex-shrink: 0;
}
.alert-filters :deep(.el-checkbox) {
  flex-shrink: 0;
}
.alert-truncated {
  margin-bottom: 12px;
}
.alert-title {
  font-weight: 500;
}
.alert-description {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  margin-top: 2px;
}
.alert-footer {
  display: flex;
  justify-content: flex-end;
  padding-top: 12px;
}
.mute-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  margin-bottom: 12px;
}
.mute-field {
  display: flex;
  align-items: center;
  gap: 12px;
}
.mute-label {
  width: 100px;
  flex-shrink: 0;
  font-size: 13px;
}
</style>
