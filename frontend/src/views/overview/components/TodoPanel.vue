<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import type { TodoItem } from '../composables/useOverviewTodo'

defineProps<{
  todos: TodoItem[]
}>()

const router = useRouter()
const { t } = useI18n()

const iconFor: Record<TodoItem['severity'], string> = {
  danger: 'CircleCheckFilled',
  warning: 'WarningFilled',
  info: 'InfoFilled'
}

function go(to: string) {
  router.push(to)
}
</script>

<template>
  <el-card class="todo-panel" shadow="never">
    <template #header>
      <span class="todo-title">{{ t('overview.todo.title') }}</span>
    </template>
    <ul v-if="todos.length" class="todo-list">
      <li
        v-for="item in todos"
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
    <div v-else class="todo-empty">{{ t('overview.todo.allClear') }}</div>
  </el-card>
</template>

<style scoped>
.todo-panel {
  min-height: 180px;
}

.todo-title {
  font-weight: 600;
  color: var(--ja-text-primary);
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

.todo-empty {
  color: var(--ja-text-secondary);
  padding: 24px 8px;
  text-align: center;
}
</style>
