<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->

<script setup lang="ts">
/**
 * P1 场景主动提示（方案 §4.6）：在密钥/额度/账单页浮现「问 AI 助手」入口。
 *
 * <p>点击后打开全局 Copilot 并自动带入该场景的预置问句——用户不必面对空白侧栏
 * 自己组织问题。只在助手总闸开启时显示，避免关闭态给死入口。</p>
 */
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElButton, ElIcon } from 'element-plus'
import { ChatDotRound } from '@element-plus/icons-vue'
import { useCopilot } from '@/composables/useCopilot'

const props = withDefaults(defineProps<{
  /** 预置问句（通常是 i18n 文案键解析后的文本）。 */
  question: string
  /** 场景标识（写入 question 前缀，便于用户理解问的是什么）。 */
  scene?: string
}>(), { scene: '' })

const { t } = useI18n()
const { open, enabled } = useCopilot()

const label = computed(() => t('assistant.hint.label'))

const ask = () => {
  if (!enabled.value) return
  open({ question: props.question, taskType: 'config-qa' })
}
</script>

<template>
  <el-button
    v-if="enabled"
    text
    size="small"
    class="assistant-context-hint"
    :aria-label="label"
    @click="ask"
  >
    <el-icon><ChatDotRound /></el-icon>
    <span>{{ label }}</span>
  </el-button>
</template>

<style scoped>
.assistant-context-hint {
  color: var(--el-color-primary);
  font-size: 12px;
}

.assistant-context-hint :deep(.el-icon) {
  margin-right: 4px;
}
</style>
