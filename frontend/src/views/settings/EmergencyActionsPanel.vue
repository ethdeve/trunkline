<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
-->

<script setup lang="ts">
/**
 * 应急操作面板（P15）
 *
 * 五类动作统一走「先预览影响面 → 二次确认 → 再执行」，避免一键清空缓存/熔断带来的误操作。
 * 后端 preview 端点只读；执行端点仍由 /api/monitoring/** 固定角色矩阵保护。
 */
import { ElMessage, ElMessageBox } from 'element-plus'
import { useI18n } from 'vue-i18n'
import {
  previewEmergencyAction,
  executeEmergencyAction,
  type EmergencyAction
} from '@/api/emergency'

const { t } = useI18n()

const ACTIONS: EmergencyAction[] = [
  'clear-cache',
  'reset-errors',
  'force-recovery',
  'breaker-open',
  'breaker-close'
]

const actionLabel = (action: EmergencyAction) => t(`settings.emergency.actions.${action}`)
const impactLabel = (key: string) => t(`settings.emergency.impact.${key}`)

async function handleAction(action: EmergencyAction) {
  const preview = await previewEmergencyAction(action).catch(() => null)
  if (!preview?.success || !preview.data) {
    ElMessage.error(t('settings.emergency.previewFailed'))
    return
  }

  const impact = Object.entries(preview.data.impact)
    .map(([key, value]) => `${impactLabel(key)}: ${String(value)}`)
    .join('\n')

  let payload: Record<string, string> | undefined
  if (action === 'reset-errors') {
    try {
      const component = await ElMessageBox.prompt(t('settings.emergency.component'), actionLabel(action))
      const operation = await ElMessageBox.prompt(t('settings.emergency.operation'), actionLabel(action))
      payload = { component: component.value, operation: operation.value }
    } catch {
      return
    }
  }

  try {
    await ElMessageBox.confirm(
      `${t('settings.emergency.confirmHint')}\n\n${impact}`,
      actionLabel(action),
      {
        type: 'warning',
        confirmButtonText: t('settings.emergency.confirm'),
        cancelButtonText: t('settings.emergency.cancel')
      }
    )
  } catch {
    return
  }

  const result = await executeEmergencyAction(action, payload).catch(() => null)
  if (result?.success) {
    ElMessage.success(t('settings.emergency.executed'))
  } else {
    ElMessage.error(result?.message || t('settings.emergency.executeFailed'))
  }
}
</script>

<template>
  <div class="emergency-panel">
    <el-alert type="warning" :closable="false" :title="t('settings.emergency.alert')" />
    <div class="emergency-actions">
      <el-button
        v-for="action in ACTIONS"
        :key="action"
        type="warning"
        plain
        @click="handleAction(action)"
      >
        {{ actionLabel(action) }}
      </el-button>
    </div>
  </div>
</template>

<style scoped>
.emergency-panel {
  padding: 4px 0;
}
.emergency-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}
</style>
