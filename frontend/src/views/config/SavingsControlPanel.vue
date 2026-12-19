<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->

<script setup lang="ts">
/**
 * 全局配置 → 节降成本 tab（落地方案 C0.3）
 *
 * <p>三块卡片：</p>
 * <ol>
 *   <li><b>一键止损</b>（A 类）：kill-switch.feature / routing.enabled /
 *       fallback.price-guard.enabled，开关 + 二次确认，切换 <1s 生效；</li>
 *   <li><b>运营参数</b>（B 类）：比例 / 阈值类表单，带 min/max 前端校验 + 失败回弹；</li>
 *   <li><b>需重启生效</b>（C 类）：只读灰显列表，改配置文件后重启才生效。</li>
 * </ol>
 */
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { i18n } from '@/i18n'
import {
  fetchSavingsConfig,
  updateSavingsConfig,
  type SavingsConfigItem
} from '@/api/savingsConfig'
import { useCopilot } from '@/composables/useCopilot'

const { t, locale } = useI18n()

/** 键旁行内解释入口（A6）：AI 助手总闸开启时才渲染，问题自动带当前键名。 */
const copilot = useCopilot()
const canExplain = computed(() => copilot.enabled.value)

const loading = ref(false)
const allItems = ref<SavingsConfigItem[]>([])
const savingKey = ref<string | null>(null)

/** A 类：一键止损开关（含 capability-floor，共 4 键，与 SavingsConfigKeys Tier.A 对齐） */
const A_KEYS = [
  'trunkline.savings.governance.kill-switch.feature',
  'trunkline.savings.routing.enabled',
  'trunkline.savings.fallback.price-guard.enabled',
  'trunkline.savings.capability-floor.enabled'
]
/** B 类展示白名单（运营常用参数；其余 B 键仍可由 API 读写，不在页面铺开） */
const B_KEYS = [
  'trunkline.savings.cache.semantic.threshold-high',
  'trunkline.savings.cache.semantic.threshold-low',
  'trunkline.savings.guard.min-saving-ratio',
  'trunkline.savings.governance.budget.threshold-percent'
]

const itemsByKey = computed(() => {
  const map = new Map<string, SavingsConfigItem>()
  for (const item of allItems.value) map.set(item.key, item)
  return map
})

const aItems = computed(() => A_KEYS.map(k => itemsByKey.value.get(k)).filter((x): x is SavingsConfigItem => !!x))
const bItems = computed(() => B_KEYS.map(k => itemsByKey.value.get(k)).filter((x): x is SavingsConfigItem => !!x))
const cItems = computed(() => allItems.value.filter(i => i.tier === 'C'))

const load = async (): Promise<void> => {
  loading.value = true
  try {
    allItems.value = await fetchSavingsConfig()
  } catch {
    ElMessage.error(t('globalSettings.savings.loadFailed'))
    allItems.value = []
  } finally {
    loading.value = false
  }
}

/** A 类布尔开关：二次确认后写 */
const toggleA = async (item: SavingsConfigItem): Promise<void> => {
  const next = item.value === 'true' ? 'false' : 'true'
  try {
    await ElMessageBox.confirm(
      t('globalSettings.savings.confirmBody', { key: item.key, next }),
      t('globalSettings.savings.confirmTitle'),
      { type: 'warning' }
    )
  } catch {
    return // 用户取消
  }
  await writeValue(item, next)
}

/** A 类枚举（kill-switch.feature）：下拉选择，切换二次确认 */
const setEnumA = async (item: SavingsConfigItem, next: string): Promise<void> => {
  if (next === item.value) return
  try {
    await ElMessageBox.confirm(
      t('globalSettings.savings.confirmBody', { key: item.key, next }),
      t('globalSettings.savings.confirmTitle'),
      { type: 'warning' }
    )
  } catch {
    return
  }
  await writeValue(item, next)
}

/** B 类参数：前端 min/max 校验 + 失败回弹 */
const writeB = async (item: SavingsConfigItem, raw: string): Promise<void> => {
  const num = Number(raw)
  if (!Number.isFinite(num)) {
    ElMessage.warning(t('globalSettings.savings.invalidNumber'))
    return
  }
  if (item.key.endsWith('threshold-percent') && (num < 1 || num > 100)) {
    ElMessage.warning(t('globalSettings.savings.rangeHint', { min: 1, max: 100 }))
    return
  }
  if (!item.key.endsWith('threshold-percent') && (num < 0 || num > 1)) {
    ElMessage.warning(t('globalSettings.savings.rangeHint', { min: 0, max: 1 }))
    return
  }
  await writeValue(item, num)
}

/** 统一写入口：成功后刷新，失败回弹旧值（不改本地状态） */
const writeValue = async (item: SavingsConfigItem, value: string | number): Promise<void> => {
  savingKey.value = item.key
  try {
    await updateSavingsConfig(item.key, value)
    ElMessage.success(t('globalSettings.savings.saved'))
    await load()
  } catch (err: unknown) {
    const code = (err as { response?: { data?: { errorCode?: string } } })?.response?.data?.errorCode
    if (code === 'CLUSTER_EVENTS_DISABLED') {
      ElMessage.error(t('globalSettings.savings.clusterEventsDisabled'))
    } else if (code === 'PRICE_UNAVAILABLE') {
      ElMessage.error(t('globalSettings.savings.priceUnavailable'))
    } else if (code === 'IMMUTABLE_AT_RUNTIME') {
      ElMessage.error(t('globalSettings.savings.immutable'))
    } else {
      ElMessage.error(t('globalSettings.savings.saveFailed'))
    }
    // 失败回弹：重新拉取真实值，恢复输入框
    await load()
  } finally {
    savingKey.value = null
  }
}

/** 键去掉统一前缀后的路径（keyInfo 以此为字面键，路径里的点不参与嵌套解析） */
const keyPath = (key: string): string =>
  key.startsWith('trunkline.savings.') ? key.slice('trunkline.savings.'.length) : key

/** keyInfo 字面键映射：路径含点（如 routing.enabled）不能走 t() 的嵌套解析，直接按整键取 */
const keyInfoMap = computed<Record<string, { name?: string; desc?: string }>>(() => {
  const msg = i18n.global.getLocaleMessage(locale.value) as {
    globalSettings?: { savings?: { keyInfo?: Record<string, { name?: string; desc?: string }> } }
  }
  return msg?.globalSettings?.savings?.keyInfo ?? {}
})

/** 展示名：keyInfo 字面键优先，回落旧短名词条，最后回落路径本身 */
const displayName = (key: string): string => {
  const info = keyInfoMap.value[keyPath(key)]
  if (info?.name) return info.name
  const short = key.split('.').pop() ?? key
  return t(`globalSettings.savings.keys.${short}`, short)
}

/** 一句话人话说明：keyInfo.<path>.desc，没有则空串（模板里不渲染） */
const descFor = (key: string): string => keyInfoMap.value[keyPath(key)]?.desc ?? ''

/** kill-switch 三态的人话选项 */
const killSwitchOptions = [
  { value: 'LIVE', labelKey: 'live' },
  { value: 'HUMAN_ONLY', labelKey: 'humanOnly' },
  { value: 'HALTED', labelKey: 'halted' }
]

onMounted(load)
</script>

<template>
  <div v-loading="loading">
    <!-- 一键止损（A 类） -->
    <el-card shadow="never" class="savings-card">
      <template #header>
        <div class="card-header">
          <span class="card-title">{{ t('globalSettings.savings.stopLoss.title') }}</span>
          <span class="card-badge">A</span>
        </div>
      </template>
      <p class="card-desc">{{ t('globalSettings.savings.stopLoss.desc') }}</p>
      <div v-for="item in aItems" :key="item.key" class="row">
        <div class="row-label">
          <div class="row-name">
            {{ displayName(item.key) }}
            <el-button v-if="canExplain" link type="primary" size="small" class="row-explain"
              @click="copilot.open({ key: item.key, taskType: 'A6', question: t('assistant.config.explainQuestion', { name: displayName(item.key) }) })">
              {{ t('assistant.config.explain') }}
            </el-button>
          </div>
          <div v-if="descFor(item.key)" class="row-desc">{{ descFor(item.key) }}</div>
          <div class="row-key">{{ item.key }}</div>
        </div>
        <el-select
          v-if="item.key.endsWith('kill-switch.feature')"
          :model-value="item.value"
          size="small"
          :disabled="!item.editable || savingKey === item.key"
          @change="(v: string) => setEnumA(item, v)"
        >
          <el-option
            v-for="opt in killSwitchOptions"
            :key="opt.value"
            :value="opt.value"
            :label="t(`globalSettings.savings.killSwitch.${opt.labelKey}`)"
          >
            <div class="option-line">
              <span class="option-label">{{ t(`globalSettings.savings.killSwitch.${opt.labelKey}`) }}</span>
              <span class="option-desc">{{ t(`globalSettings.savings.killSwitch.${opt.labelKey}Desc`) }}</span>
            </div>
          </el-option>
        </el-select>
        <el-switch
          v-else
          :model-value="item.value === 'true'"
          :disabled="!item.editable || savingKey === item.key"
          @change="() => toggleA(item)"
        />
      </div>
    </el-card>

    <!-- 运营参数（B 类） -->
    <el-card shadow="never" class="savings-card">
      <template #header>
        <div class="card-header">
          <span class="card-title">{{ t('globalSettings.savings.ops.title') }}</span>
          <span class="card-badge card-badge--b">B</span>
        </div>
      </template>
      <p class="card-desc">{{ t('globalSettings.savings.ops.desc') }}</p>
      <div v-for="item in bItems" :key="item.key" class="row">
        <div class="row-label">
          <div class="row-name">
            {{ displayName(item.key) }}
            <el-button v-if="canExplain" link type="primary" size="small" class="row-explain"
              @click="copilot.open({ key: item.key, taskType: 'A6', question: t('assistant.config.explainQuestion', { name: displayName(item.key) }) })">
              {{ t('assistant.config.explain') }}
            </el-button>
          </div>
          <div v-if="descFor(item.key)" class="row-desc">{{ descFor(item.key) }}</div>
          <div class="row-key">{{ item.key }}</div>
        </div>
        <el-input-number
          :model-value="Number(item.value)"
          :min="0"
          :max="item.key.endsWith('threshold-percent') ? 100 : 1"
          :step="item.key.endsWith('threshold-percent') ? 1 : 0.01"
          :precision="item.key.endsWith('threshold-percent') ? 0 : 2"
          size="small"
          :disabled="!item.editable || savingKey === item.key"
          @change="(v: number) => writeB(item, String(v))"
        />
      </div>
    </el-card>

    <!-- 需重启生效（C 类） -->
    <el-card shadow="never" class="savings-card">
      <template #header>
        <div class="card-header">
          <span class="card-title">{{ t('globalSettings.savings.cold.title') }}</span>
          <span class="card-badge card-badge--c">C</span>
        </div>
      </template>
      <p class="card-desc">{{ t('globalSettings.savings.cold.desc') }}</p>
      <div class="cold-list">
        <div v-for="item in cItems" :key="item.key" class="cold-item">
          <div class="cold-text">
            <span class="cold-name">{{ displayName(item.key) }}</span>
            <el-button v-if="canExplain" link type="primary" size="small" class="row-explain"
              @click="copilot.open({ key: item.key, taskType: 'A6', question: t('assistant.config.explainQuestion', { name: displayName(item.key) }) })">
              {{ t('assistant.config.explain') }}
            </el-button>
            <span v-if="descFor(item.key)" class="cold-desc">{{ descFor(item.key) }}</span>
            <span class="cold-key">{{ item.key }}</span>
          </div>
        </div>
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.savings-card {
  margin-bottom: 16px;
}
.card-header {
  display: flex;
  align-items: center;
  gap: 8px;
}
.card-title {
  font-weight: 600;
}
.card-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border-radius: 4px;
  font-size: 12px;
  color: #fff;
  background: var(--el-color-danger);
}
.card-badge--b { background: var(--el-color-warning); }
.card-badge--c { background: var(--el-color-info); }
.card-desc {
  margin: 0 0 12px;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--ja-text-secondary);
}
.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.row:last-child { border-bottom: none; }
.row-name { font-size: 13px; font-weight: 500; }
.row-desc {
  font-size: 12px;
  color: var(--ja-text-secondary);
  margin-top: 2px;
  max-width: 560px;
  line-height: 1.5;
}
.row-key {
  font-size: 11px;
  color: var(--el-text-color-secondary);
  font-family: monospace;
}
.option-line {
  display: flex;
  flex-direction: column;
  padding: 2px 0;
}
.option-label { font-size: 13px; }
.option-desc {
  font-size: 11.5px;
  color: var(--el-text-color-secondary);
  line-height: 1.4;
}
.cold-list {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
  gap: 6px 16px;
}
.cold-item {
  padding: 4px 0;
  opacity: 0.75;
}
.cold-text {
  display: flex;
  flex-direction: column;
  gap: 1px;
}
.cold-name { font-size: 12.5px; font-weight: 500; }
.cold-desc {
  font-size: 11.5px;
  color: var(--ja-text-secondary);
  line-height: 1.45;
}
.cold-key {
  font-size: 11px;
  font-family: monospace;
  color: var(--el-text-color-secondary);
}
.row-explain {
  margin-left: 6px;
  height: auto;
  padding: 0;
  font-size: 11px;
  vertical-align: baseline;
}
</style>
