<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->

<script setup lang="ts">
/**
 * 配置页「AI 助手」分区（方案 §3.3.2 / §7）。
 *
 * <p>渲染 assistant 全部键的人话名称/说明/当前值，支持管理员热改（即时生效无需重启）；
 * 出处 chip 点 assistant 键可跳到这里并高亮定位。全部键仍是 L3 禁区：AI 只能解释、
 * 不能代为修改。generator-model / fallback-model / embedding-model 从「助手可调用
 * chat 模型」下拉选择（与 /v1/models 同源的路由分组名，allow-create 覆盖手填）；
 * 无可用模型时显示引导卡跳转接入管理添加厂商并建分组，返回后自动刷新。</p>
 */

import { computed, onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { ElAlert, ElButton, ElInput, ElInputNumber, ElMessage, ElOption, ElSelect, ElSwitch, ElTable, ElTableColumn, ElTag } from 'element-plus'
import { getAssistantConfig, getAssistantCost, getAssistantModels, getAssistantAnalytics, updateAssistantConfig, type AssistantConfigItem, type AssistantCost, type AssistantAnalytics } from '@/api/assistant'
import { useCopilot } from '@/composables/useCopilot'

interface Props {
  /** 出处 chip 跳转时带来的定位键（完整键名）。 */
  highlightKey?: string
}

const props = withDefaults(defineProps<Props>(), { highlightKey: '' })
const { t } = useI18n()
const router = useRouter()
const copilot = useCopilot()

/** 完整键 → i18n keyInfo 短名。 */
const KEY_ALIAS: Record<string, string> = {
  'trunkline.assistant.enabled': 'enabled',
  'trunkline.assistant.generator-model': 'generatorModel',
  'trunkline.assistant.fallback-model': 'fallbackModel',
  'trunkline.assistant.rate-limit-per-min': 'rateLimitPerMin',
  'trunkline.assistant.max-output-tokens': 'maxOutputTokens',
  'trunkline.assistant.qa-max-output-tokens': 'qaMaxOutputTokens',
  'trunkline.assistant.timeout-seconds': 'timeoutSeconds',
  'trunkline.assistant.loopback-url': 'loopbackUrl',
  'trunkline.assistant.embedding-model': 'embeddingModel'
}

const BOOL_KEYS = new Set(['trunkline.assistant.enabled'])
const NUMBER_KEYS = new Set([
  'trunkline.assistant.rate-limit-per-min',
  'trunkline.assistant.max-output-tokens',
  'trunkline.assistant.qa-max-output-tokens',
  'trunkline.assistant.timeout-seconds'
])
/** 模型类键：下拉选接入管理的可用 chat 模型（allow-create 覆盖未注册模型）。 */
const MODEL_KEYS = new Set([
  'trunkline.assistant.generator-model',
  'trunkline.assistant.fallback-model',
  'trunkline.assistant.embedding-model'
])

const items = ref<AssistantConfigItem[]>([])
/** 编辑草稿：完整键 → 值。 */
const drafts = reactive<Record<string, string>>({})
const saving = ref<string>('')
const loading = ref(false)
/** 接入管理的可用 chat 模型（下拉数据源；空 = 尚未接入厂商）。 */
const chatModels = ref<string[]>([])
const modelsLoading = ref(false)
/** 本月助手企业消耗（成本独立核算；助手系统 key 不进普通账单）。 */
const cost = ref<AssistantCost | null>(null)
const analytics = ref<AssistantAnalytics | null>(null)

const aliasOf = (fullKey: string) => KEY_ALIAS[fullKey] || ''
const nameOf = (fullKey: string) => {
  const alias = aliasOf(fullKey)
  return alias ? t(`assistant.config.keys.${alias}.name`) : fullKey
}
const descOf = (fullKey: string) => {
  const alias = aliasOf(fullKey)
  return alias ? t(`assistant.config.keys.${alias}.desc`) : ''
}

const rows = computed(() => items.value.map(item => ({
  ...item,
  name: nameOf(item.fullKey),
  desc: descOf(item.fullKey),
  highlighted: !!props.highlightKey && props.highlightKey === item.fullKey,
  editable: item.editable !== false,
  isBool: BOOL_KEYS.has(item.fullKey),
  isNumber: NUMBER_KEYS.has(item.fullKey),
  isModel: MODEL_KEYS.has(item.fullKey)
})))

const loadModels = async () => {
  modelsLoading.value = true
  try {
    const res = await getAssistantModels()
    if (res.data?.success) {
      chatModels.value = [...(res.data.data || [])].sort()
    }
  } catch {
    /* 探测失败按空列表渲染引导卡 */
  } finally {
    modelsLoading.value = false
  }
}

const load = async () => {
  loading.value = true
  try {
    const res = await getAssistantConfig()
    if (res.data?.success) {
      items.value = res.data.data || []
      items.value.forEach(item => { drafts[item.fullKey] = item.value })
    }
  } catch {
    /* 元端点失败不阻断配置页其余 tab */
  } finally {
    loading.value = false
  }
}

const loadCost = async () => {
  try {
    const res = await getAssistantCost()
    if (res.data?.success) cost.value = res.data.data || null
  } catch {
    /* 成本元端点失败不阻断配置页 */
  }
}

const loadAnalytics = async () => {
  try {
    const res = await getAssistantAnalytics()
    if (res.data?.success) analytics.value = res.data.data || null
  } catch {
    /* 分析端点失败不阻断配置页 */
  }
}

const refresh = async () => {
  await Promise.all([load(), loadModels(), loadCost(), loadAnalytics()])
}

const isDirty = (fullKey: string) => {
  const item = items.value.find(i => i.fullKey === fullKey)
  return !!item && String(drafts[fullKey] ?? '') !== String(item.value ?? '')
}

const save = async (fullKey: string) => {
  if (saving.value) return
  saving.value = fullKey
  try {
    const value = String(drafts[fullKey] ?? '')
    const res = await updateAssistantConfig(fullKey, value)
    if (res.data?.success) {
      ElMessage.success(t('assistant.config.saved'))
      await load()
    } else {
      ElMessage.error(res.data?.message || t('assistant.config.saveFailed'))
    }
  } catch (e: unknown) {
    const msg = e instanceof Error ? e.message : t('assistant.config.saveFailed')
    ElMessage.error(msg)
    await load()
  } finally {
    saving.value = ''
  }
}

/** 「改它会怎样」：带预置问句打开侧栏并自动提问，用户不必自己组织问题。 */
const askAbout = (key: string) =>
  copilot.open({
    key,
    taskType: 'A6',
    question: t('assistant.config.explainQuestion', { name: nameOf(key) })
  })
const gotoProviders = () => router.push('/providers')

onMounted(refresh)
</script>

<template>
  <div class="assistant-config">
    <div class="assistant-config__head">
      <el-alert :closable="false" show-icon type="info" :title="t('assistant.config.hint')" />
      <el-button type="primary" plain size="small" @click="copilot.open({ taskType: 'config-qa' })">
        {{ t('assistant.config.askHere') }}
      </el-button>
    </div>

    <!-- 未接入任何厂商模型：引导去接入管理（添加厂商后返回自动刷新） -->
    <el-alert
      v-if="!modelsLoading && chatModels.length === 0"
      type="warning"
      show-icon
      :closable="false"
      class="assistant-config__guide"
    >
      <template #title>
        <div class="assistant-config__guide-row">
          <span>{{ t('assistant.config.noModels') }}</span>
          <el-button type="primary" size="small" @click="gotoProviders">
            {{ t('assistant.config.gotoProviders') }}
          </el-button>
        </div>
      </template>
    </el-alert>

    <!-- 本月企业消耗：助手系统 key 的用量与普通账单隔离，在此独立核算 -->
    <el-alert
      v-if="cost"
      type="success"
      :closable="false"
      show-icon
      class="assistant-config__cost"
    >
      <template #title>
        <div class="assistant-config__cost-row">
          <span class="assistant-config__cost-title">{{ t('assistant.config.cost.title') }}</span>
          <span>{{ t('assistant.config.cost.tokens') }}: {{ cost.totalTokens.toLocaleString() }}</span>
          <span>{{ t('assistant.config.cost.tasks') }}: {{ cost.taskCount }}</span>
          <span>
            {{ t('assistant.config.cost.amount') }}:
            {{ cost.priced && cost.estimatedCostCny !== null ? '¥' + cost.estimatedCostCny : t('assistant.config.cost.unpriced') }}
          </span>
        </div>
        <div class="assistant-config__cost-hint">{{ t('assistant.config.cost.estimatedHint') }}</div>
      </template>
    </el-alert>

    <!-- P2 使用分析：命中率 / 未命中 TOP / guardrail 率 / 首字 P95，全部从审计派生 -->
    <el-alert
      v-if="analytics && analytics.total"
      type="info"
      :closable="false"
      show-icon
      class="assistant-config__analytics"
    >
      <template #title>
        <div class="assistant-config__cost-row">
          <span class="assistant-config__cost-title">{{ t('assistant.config.analytics.title') }}</span>
          <span>{{ t('assistant.config.analytics.total') }}: {{ analytics.total }}</span>
          <span>{{ t('assistant.config.analytics.hitRate') }}: {{ analytics.hitRate }}%</span>
          <span>{{ t('assistant.config.analytics.guardrailRate') }}: {{ analytics.guardrailRate }}%</span>
          <span>{{ t('assistant.config.analytics.firstTokenP95') }}: {{ analytics.firstTokenP95Ms ?? '—' }} ms</span>
        </div>
        <div v-if="analytics.topNoHitQuestions.length" class="assistant-config__cost-hint">
          {{ t('assistant.config.analytics.topNoHit') }}:
          <span v-for="item in analytics.topNoHitQuestions" :key="item.label" class="assistant-config__top-item">
            {{ item.label }} ({{ item.count }})
          </span>
        </div>
      </template>
    </el-alert>

    <el-table :data="rows" border v-loading="loading" class="assistant-config__table">
      <el-table-column :label="t('assistant.config.key')" min-width="220">
        <template #default="scope">
          <div :class="{ 'assistant-key--highlight': scope.row.highlighted }">
            <div class="assistant-key__name">{{ scope.row.name }}</div>
            <div class="assistant-key__full">{{ scope.row.fullKey }}</div>
          </div>
        </template>
      </el-table-column>
      <el-table-column min-width="280">
        <template #default="scope">
          <div class="assistant-key__desc">{{ scope.row.desc }}</div>
        </template>
      </el-table-column>
      <el-table-column :label="t('assistant.config.current')" min-width="230">
        <template #default="scope">
          <el-switch
            v-if="scope.row.isBool"
            v-model="drafts[scope.row.fullKey]"
            active-value="true"
            inactive-value="false"
            :disabled="!scope.row.editable"
          />
          <el-select
            v-else-if="scope.row.isModel"
            v-model="drafts[scope.row.fullKey]"
            size="small"
            filterable
            allow-create
            default-first-option
            :loading="modelsLoading"
            :placeholder="t('assistant.config.modelPlaceholder')"
            :disabled="!scope.row.editable"
            class="assistant-key__input"
          >
            <el-option
              v-for="m in chatModels"
              :key="m"
              :label="m"
              :value="m"
            />
          </el-select>
          <el-input-number
            v-else-if="scope.row.isNumber"
            :model-value="Number(drafts[scope.row.fullKey])"
            :min="1"
            controls-position="right"
            :disabled="!scope.row.editable"
            class="assistant-key__input"
            @update:model-value="(v: number | undefined) => { drafts[scope.row.fullKey] = String(v ?? 1) }"
          />
          <el-input
            v-else
            v-model="drafts[scope.row.fullKey]"
            size="small"
            :disabled="!scope.row.editable"
            class="assistant-key__input"
          />
        </template>
      </el-table-column>
      <el-table-column width="110" align="center">
        <template #default="scope">
          <el-button
            v-if="scope.row.editable"
            type="primary"
            size="small"
            :loading="saving === scope.row.fullKey"
            :disabled="!isDirty(scope.row.fullKey)"
            @click="save(scope.row.fullKey)"
          >
            {{ t('assistant.config.save') }}
          </el-button>
          <el-tag v-else size="small" type="info" effect="plain">{{ t('assistant.config.envOnly') }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column width="100" align="center">
        <template #default="scope">
          <el-button link type="primary" size="small" @click="askAbout(scope.row.fullKey)">
            {{ t('assistant.config.explain') }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<style scoped>
.assistant-config__head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  margin-bottom: 12px;
}

.assistant-config__head :deep(.el-alert) {
  flex: 1;
}

.assistant-config__guide {
  margin-bottom: 12px;
}

.assistant-config__guide-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.assistant-config__cost {
  margin-bottom: 12px;
}

.assistant-config__cost-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 16px;
}

.assistant-config__cost-title {
  font-weight: 600;
}

.assistant-config__cost-hint {
  margin-top: 6px;
  font-size: 12px;
  opacity: 0.8;
}

.assistant-config__table {
  width: 100%;
}

.assistant-key--highlight {
  padding: 2px 6px;
  border-left: 3px solid var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.assistant-key__name {
  font-weight: 500;
}

.assistant-key__full {
  color: var(--el-text-color-secondary);
  font-family: monospace;
  font-size: 11px;
}

.assistant-key__desc {
  color: var(--el-text-color-regular);
  font-size: 12.5px;
  line-height: 1.7;
}

.assistant-key__input {
  width: 100%;
}
</style>
