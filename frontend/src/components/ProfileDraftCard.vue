<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->

<script setup lang="ts">
/**
 * T-A2 画像草稿预览卡（方案 §3.3.2 / §3.3.4）。
 *
 * <p>草稿确认前不落库；unknown 标灰、与当前画像差异高亮。用户可编辑后再确认，
 * 失败时父组件保留草稿（本组件不自行清空），支持 409 冲突后重试。</p>
 */

import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import {
  ElButton, ElDialog, ElInput, ElOption, ElSelect, ElTable, ElTableColumn, ElTag
} from 'element-plus'
import type { ProfileDraft } from '@/api/assistant'

interface Props {
  draft: ProfileDraft
  /** 同 canonicalId 的当前画像，用于 diff 展示（新增时为空）。 */
  current?: ProfileDraft | null
  saving?: boolean
  conflict?: boolean
}

const props = withDefaults(defineProps<Props>(), {
  current: null,
  saving: false,
  conflict: false
})
const emit = defineEmits<{
  (e: 'confirm', draft: ProfileDraft): void
  (e: 'cancel'): void
  (e: 'viewLatest'): void
}>()

const { t } = useI18n()
const editMode = ref(false)
const reason = ref(props.draft.reason || '')

/** 深拷贝草稿到可编辑副本（confirm 前不改父组件状态）。 */
const model = reactive<ProfileDraft>(JSON.parse(JSON.stringify(props.draft)) as ProfileDraft)

const getPath = (obj: unknown, path: string): unknown =>
  path.split('.').reduce<unknown>((acc, part) => {
    if (acc && typeof acc === 'object') return (acc as Record<string, unknown>)[part]
    return undefined
  }, obj)

const setPath = (obj: unknown, path: string, value: unknown): void => {
  const parts = path.split('.')
  let cursor = obj as Record<string, unknown>
  for (let i = 0; i < parts.length - 1; i++) {
    cursor = cursor[parts[i]] as Record<string, unknown>
  }
  cursor[parts[parts.length - 1]] = value
}

type FieldType = 'text' | 'list' | 'level' | 'tri' | 'bool'
interface FieldRow {
  path: string
  label: string
  type: FieldType
}

const fields = computed<FieldRow[]>(() => {
  const f = (path: string, label: string, type: FieldType): FieldRow => ({ path, label, type })
  return [
    f('canonicalId', t('assistant.profile.fields.canonicalId'), 'text'),
    f('modelId', t('assistant.profile.fields.modelId'), 'text'),
    f('vendor', t('assistant.profile.fields.vendor'), 'text'),
    f('serviceType', t('assistant.profile.fields.serviceType'), 'text'),
    f('aliases', t('assistant.profile.fields.aliases'), 'list'),
    f('strengths.code', t('assistant.profile.fields.strengthsCode'), 'level'),
    f('strengths.chinese', t('assistant.profile.fields.strengthsChinese'), 'level'),
    f('strengths.math', t('assistant.profile.fields.strengthsMath'), 'level'),
    f('strengths.reasoning', t('assistant.profile.fields.strengthsReasoning'), 'level'),
    f('useCases', t('assistant.profile.fields.useCases'), 'list'),
    f('functionCall', t('assistant.profile.fields.functionCall'), 'tri'),
    f('contextWindow', t('assistant.profile.fields.contextWindow'), 'text'),
    f('multimodal', t('assistant.profile.fields.multimodal'), 'tri'),
    f('streaming', t('assistant.profile.fields.streaming'), 'bool'),
    f('cost', t('assistant.profile.fields.cost'), 'level'),
    f('latency', t('assistant.profile.fields.latency'), 'level'),
    f('description', t('assistant.profile.fields.description'), 'text')
  ]
})

const LEVELS = ['high', 'mid', 'low', 'unknown']
const TRISTATE = ['yes', 'no', 'unknown']

const display = (value: unknown, type: FieldType): string => {
  if (value === undefined || value === null || value === '') return '-'
  if (Array.isArray(value)) return value.length ? value.join(', ') : '-'
  if (typeof value === 'boolean') return value ? 'true' : 'false'
  return String(value)
}

const isUnknown = (value: unknown) => value === 'unknown' || value === undefined || value === ''

const isDiff = (path: string) => {
  if (!props.current) return false
  const before = getPath(props.current, path)
  const after = getPath(model, path)
  return JSON.stringify(before ?? null) !== JSON.stringify(after ?? null)
}

const setList = (path: string, value: string) => {
  setPath(model, path, value.split(/[,，]/).map(s => s.trim()).filter(Boolean))
}

const onConfirm = () => {
  const result: ProfileDraft = JSON.parse(JSON.stringify(model)) as ProfileDraft
  result.reason = reason.value.trim() || undefined
  emit('confirm', result)
}
</script>

<template>
  <el-dialog
    :model-value="true"
    :title="t('assistant.profile.draftTitle')"
    width="760px"
    top="6vh"
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    @close="emit('cancel')"
  >
    <div class="draft-hint">{{ t('assistant.profile.draftHint') }}</div>
    <div v-if="conflict" class="draft-conflict">
      {{ t('assistant.profile.conflict') }}
      <el-button link type="primary" @click="emit('viewLatest')">
        {{ t('assistant.profile.viewLatest') }}
      </el-button>
    </div>

    <el-table :data="fields" border class="draft-table" max-height="52vh">
      <el-table-column :label="t('assistant.profile.field')" width="170" prop="label" />
      <el-table-column :label="t('assistant.profile.value')">
        <template #default="scope">
          <div v-if="editMode && scope.row.type === 'text'">
            <el-input v-model="model[scope.row.path as keyof ProfileDraft] as string" size="small" />
          </div>
          <div v-else-if="editMode && scope.row.type === 'list'">
            <el-input
              :model-value="display(getPath(model, scope.row.path), 'list')"
              size="small"
              @update:model-value="setList(scope.row.path, $event)"
            />
          </div>
          <div v-else-if="editMode && (scope.row.type === 'level' || scope.row.type === 'tri')">
            <el-select
              :model-value="getPath(model, scope.row.path) as string"
              size="small"
              style="width: 140px"
              @update:model-value="setPath(model, scope.row.path, $event)"
            >
              <el-option
                v-for="opt in scope.row.type === 'level' ? LEVELS : TRISTATE"
                :key="opt"
                :label="opt"
                :value="opt"
              />
            </el-select>
          </div>
          <div v-else-if="editMode && scope.row.type === 'bool'">
            <el-select
              :model-value="Boolean(getPath(model, scope.row.path))"
              size="small"
              style="width: 100px"
              @update:model-value="setPath(model, scope.row.path, $event)"
            >
              <el-option label="true" :value="true" />
              <el-option label="false" :value="false" />
            </el-select>
          </div>
          <div v-else class="draft-value" :class="{ 'draft-value--unknown': isUnknown(getPath(model, scope.row.path)), 'draft-value--diff': isDiff(scope.row.path) }">
            {{ display(getPath(model, scope.row.path), scope.row.type) }}
            <span v-if="isUnknown(getPath(model, scope.row.path))" class="draft-unknown-tag">
              {{ t('assistant.profile.unknown') }}
            </span>
          </div>
        </template>
      </el-table-column>
      <el-table-column :label="t('assistant.profile.current')" width="190">
        <template #default="scope">
          <span class="draft-current">{{ display(getPath(props.current, scope.row.path), scope.row.type) }}</span>
        </template>
      </el-table-column>
    </el-table>

    <div class="draft-reason">
      <span>{{ t('assistant.profile.reason') }}</span>
      <el-input v-model="reason" size="small" :placeholder="t('assistant.profile.reasonPlaceholder')" />
    </div>

    <template #footer>
      <el-button @click="emit('cancel')">{{ t('assistant.profile.cancel') }}</el-button>
      <el-button @click="editMode = !editMode">
        {{ editMode ? t('modelCapability.filter.apply') : t('assistant.profile.edit') }}
      </el-button>
      <el-button type="primary" :loading="saving" :disabled="!model.modelId?.trim()" @click="onConfirm">
        {{ saving ? t('assistant.profile.saving') : t('assistant.profile.confirm') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.draft-hint {
  margin-bottom: 10px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.7;
}

.draft-conflict {
  margin-bottom: 10px;
  padding: 8px 10px;
  border-radius: 4px;
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
}

.draft-table {
  width: 100%;
}

.draft-value {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  word-break: break-word;
}

.draft-value--unknown {
  color: var(--el-text-color-placeholder);
}

.draft-value--diff {
  padding: 1px 6px;
  border-left: 3px solid var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.draft-unknown-tag {
  font-size: 11px;
}

.draft-current {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  word-break: break-word;
}

.draft-reason {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
  font-size: 12px;
}
</style>
