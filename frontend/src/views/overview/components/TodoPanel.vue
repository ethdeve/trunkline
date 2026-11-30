<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import type { HealthCheckItem } from '../composables/usePlatformHealthCheck'

/**
 * 区块 C 平台体检（阶段 R 重做）：只列「现在不对劲的事」，每条 = 异常描述 + 跳哪处理。
 * 2026-11-30 布局降噪（用户反馈「与状态条重复」）：全绿时收起为一行窄条——
 * 体检的价值在出事时（聚合清单 + 跳转），没事时不占一整块屏。
 */
defineProps<{
  checks: HealthCheckItem[]
}>()

const router = useRouter()
const { t } = useI18n()

const iconFor: Record<HealthCheckItem['severity'], string> = {
  danger: 'CircleCheckFilled',
  warning: 'WarningFilled',
  info: 'InfoFilled'
}

function go(to: string) {
  router.push(to)
}
</script>

<template>
  <!-- 全绿：一行窄条，不展开卡片 -->
  <div v-if="!checks.length" class="todo-slim" @click="go('/settings/monitoring')">
    <span class="clear-dot" />
    <span class="slim-title">{{ t('overview.check.title') }}</span>
    <span class="slim-sep">·</span>
    <span class="slim-text">{{ t('overview.check.allClear') }}</span>
  </div>

  <!-- 有异常：完整清单卡 -->
  <el-card v-else class="todo-panel" shadow="never">
    <template #header>
      <span class="todo-title">{{ t('overview.check.title') }}</span>
    </template>
    <ul class="todo-list">
      <li
        v-for="item in checks"
        :key="item.key"
        class="todo-row"
        :class="`sev-${item.severity}`"
        @click="go(item.to)"
      >
        <el-icon class="todo-icon"><component :is="iconFor[item.severity]" /></el-icon>
        <span class="todo-text">{{ t(item.labelKey, item.params || {}) }}</span>
        <el-icon class="todo-arrow"><ArrowRight /></el-icon>
      </li>
    </ul>
  </el-card>
</template>

<style scoped>
.todo-panel {
  min-height: 120px;
}

.todo-title {
  font-weight: 600;
  color: var(--ja-text-primary);
}

/* 全绿窄条：贴在状态条下方，一行高度 */
.todo-slim {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px;
  border: 1px solid var(--ja-border-light);
  border-radius: var(--ja-radius-sm, 6px);
  background: var(--ja-bg-primary, #fff);
  cursor: pointer;
  font-size: 13px;
}

.todo-slim:hover {
  background: var(--ja-primary-light-9);
}

.slim-title {
  font-weight: 600;
  color: var(--ja-text-primary);
}

.slim-sep {
  color: var(--ja-text-secondary);
}

.slim-text {
  color: var(--ja-success);
}

.todo-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.todo-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 8px;
  border-bottom: 1px solid var(--ja-border-light);
  cursor: pointer;
  border-radius: var(--ja-radius-sm);
}

.todo-row:last-child {
  border-bottom: none;
}

.todo-row:hover {
  background: var(--ja-primary-light-9);
}

.todo-icon {
  font-size: 16px;
  flex: 0 0 auto;
}

.todo-text {
  flex: 1;
  color: var(--ja-text-regular);
}

.todo-arrow {
  color: var(--ja-text-secondary);
  flex: 0 0 auto;
}

.sev-danger .todo-icon,
.sev-danger .todo-text {
  color: var(--ja-danger);
}

.sev-warning .todo-icon,
.sev-warning .todo-text {
  color: var(--ja-warning);
}

.sev-info .todo-icon {
  color: var(--ja-info, var(--ja-text-secondary));
}

.clear-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--ja-success);
  display: inline-block;
}
</style>
