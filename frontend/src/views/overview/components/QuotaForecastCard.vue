<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { onMounted, computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { getQuotaForecast, type QuotaForecastItem, type QuotaForecastResponse } from '@/api/quota'
import { getApiKeys } from '@/api/apiKey'
import { formatMoney } from '@/utils/format'

/**
 * 区块 D3 配额触顶预测（v0.3.0「看得更清」V0-3）：
 * 按 API Key + 窗口查询额度耗尽预测。口径与后端一致——burnRate 是本窗口累计均值
 * （非滑动瞬时速率），exhaustedAt 只在本自然窗口内预测、跨窗口不外推；
 * LOW 置信度（样本不足）与边界（账本关闭 / Key 不存在 / 无账本行）只显示原因不编时间。
 */
const { t } = useI18n()

/** 全局统计口径；cost 时「已用」列显示该 Key 本窗口已定价金额 */
const props = defineProps<{ metric?: 'token' | 'cost' }>()
const isCost = computed(() => props.metric === 'cost')

const keyOptions = ref<{ keyId: string; label: string }[]>([])
const apiKeyId = ref('')
const window = ref<'MINUTE' | 'HOUR' | 'DAY' | 'MONTH'>('DAY')
const loading = ref(false)
const result = ref<QuotaForecastResponse | null>(null)

const windowOptions: Array<'MINUTE' | 'HOUR' | 'DAY' | 'MONTH'> = ['MINUTE', 'HOUR', 'DAY', 'MONTH']

onMounted(async () => {
  try {
    const list = await getApiKeys()
    keyOptions.value = (list.items || []).map((k) => ({
      keyId: k.keyId,
      label: k.description ? `${k.keyId} · ${k.description}` : k.keyId
    }))
    if (keyOptions.value.length > 0) {
      apiKeyId.value = keyOptions.value[0].keyId
      await fetchForecast()
    }
  } catch {
    // Key 列表拿不到（权限 / 网络）时保持空态，不阻塞页面其余区块
  }
})

async function fetchForecast() {
  if (!apiKeyId.value) return
  loading.value = true
  try {
    result.value = await getQuotaForecast(apiKeyId.value, window.value)
  } catch {
    ElMessage.error(t('overview.forecast.loadFailed'))
  } finally {
    loading.value = false
  }
}

/** 顶层边界 → 展示文案（reason 非空时 items 恒为空） */
function topReasonText(): string {
  switch (result.value?.reason) {
    case 'LEDGER_DISABLED':
      return t('overview.forecast.reasonLedgerDisabled')
    case 'API_KEY_NOT_FOUND':
      return t('overview.forecast.reasonKeyNotFound')
    case 'NO_USAGE':
      return t('overview.forecast.reasonNoUsage')
    default:
      return t('overview.forecast.noData')
  }
}

/** 条目边界 → 展示文案（耗尽时间位置显示） */
function itemReasonText(item: QuotaForecastItem): string {
  switch (item.reason) {
    case 'UNLIMITED':
      return t('overview.forecast.reasonUnlimited')
    case 'EXHAUSTED':
      return t('overview.forecast.reasonExhausted')
    case 'NO_CONSUMPTION':
      return t('overview.forecast.reasonNoConsumption')
    case 'LOW_CONFIDENCE':
      return t('overview.forecast.reasonLowConfidence')
    case 'NEXT_WINDOW_NO_EXHAUST':
      return t('overview.forecast.reasonNextWindow')
    default:
      return ''
  }
}

function formatExhaustedAt(item: QuotaForecastItem): string {
  if (item.exhaustedAt) {
    return String(item.exhaustedAt).slice(0, 19).replace('T', ' ')
  }
  return itemReasonText(item) || t('overview.forecast.noExhaustTime')
}

function metricLabel(metric: string): string {
  return metric === 'REQUESTS' ? t('overview.forecast.metricRequests') : t('overview.forecast.metricTokens')
}

function confidenceType(confidence: string): 'success' | 'warning' | 'info' {
  if (confidence === 'HIGH') return 'success'
  if (confidence === 'MEDIUM') return 'warning'
  return 'info'
}
</script>

<template>
  <el-card class="forecast-card" shadow="never">
    <template #header>
      <div class="forecast-header">
        <span class="forecast-title">{{ t('overview.forecast.title') }}</span>
        <div class="forecast-controls" @click.stop>
          <el-select
            v-model="apiKeyId"
            size="small"
            filterable
            class="key-select"
            :placeholder="t('overview.forecast.selectKey')"
            @change="fetchForecast"
          >
            <el-option
              v-for="k in keyOptions"
              :key="k.keyId"
              :value="k.keyId"
              :label="k.label"
            />
          </el-select>
          <el-select
            v-model="window"
            size="small"
            class="window-select"
            @change="fetchForecast"
          >
            <el-option v-for="w in windowOptions" :key="w" :value="w" :label="t(`overview.forecast.window.${w}`)" />
          </el-select>
          <el-button size="small" :loading="loading" @click="fetchForecast">
            {{ t('overview.forecast.refresh') }}
          </el-button>
        </div>
      </div>
    </template>

    <div v-if="keyOptions.length === 0" class="forecast-empty">
      {{ t('overview.forecast.noKeys') }}
    </div>
    <div v-else-if="loading" v-loading="true" class="forecast-loading" />
    <div v-else-if="!result || result.items.length === 0" class="forecast-empty">
      {{ topReasonText() }}
    </div>
    <el-table v-else :data="result.items" size="small">
      <el-table-column :label="t('overview.forecast.colMetric')" width="110">
        <template #default="{ row }">{{ metricLabel(row.metric) }}</template>
      </el-table-column>
      <el-table-column :label="isCost ? t('overview.forecast.colUsageCost') : t('overview.forecast.colUsage')" min-width="140">
        <template #default="{ row }">
          <template v-if="isCost">
            <span class="fc-money">{{ formatMoney(row.cost) }}</span>
          </template>
          <template v-else>
            {{ row.used.toLocaleString('zh-CN') }}
            /
            <template v-if="row.remaining === -1">{{ t('overview.forecast.unlimited') }}</template>
            <template v-else>{{ (row.requestLimit > 0 && row.metric === 'REQUESTS' ? row.requestLimit : row.tokenLimit).toLocaleString('zh-CN') }}</template>
          </template>
        </template>
      </el-table-column>
      <el-table-column :label="t('overview.forecast.colBurnRate')" min-width="120">
        <template #default="{ row }">
          {{ row.burnRatePerMinute.toFixed(2) }} {{ t('overview.forecast.perMinute') }}
        </template>
      </el-table-column>
      <el-table-column :label="t('overview.forecast.colExhaustedAt')" min-width="180">
        <template #default="{ row }">{{ formatExhaustedAt(row) }}</template>
      </el-table-column>
      <el-table-column :label="t('overview.forecast.colConfidence')" width="100">
        <template #default="{ row }">
          <el-tag :type="confidenceType(row.confidence)" size="small">
            {{ t(`overview.forecast.confidence.${row.confidence}`) }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>
    <div v-if="result && result.items.length > 0" class="forecast-note">
      {{ t('overview.forecast.note') }}
    </div>
  </el-card>
</template>

<style scoped>
.forecast-card {
  min-width: 0;
}

.forecast-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.forecast-title {
  font-weight: 600;
  color: var(--ja-text-primary);
}

.forecast-controls {
  display: flex;
  align-items: center;
  gap: 8px;
}

.key-select {
  width: 260px;
}

.window-select {
  width: 110px;
}

.forecast-empty,
.forecast-loading {
  min-height: 80px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--ja-text-secondary);
  font-size: 13px;
}

.forecast-note {
  margin-top: 8px;
  color: var(--ja-text-secondary);
  font-size: 12px;
}

.fc-money {
  font-weight: 600;
  color: var(--el-color-success, #67c23a);
  font-variant-numeric: tabular-nums;
}
</style>
