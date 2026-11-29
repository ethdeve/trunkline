<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { DashboardMetrics } from '@/api/overview'

const props = defineProps<{
  metrics: DashboardMetrics | null
}>()

const { t } = useI18n()

/** 把无类型 Map 拍平成 key:value 行，只保留标量值（跳过对象/数组/null） */
function flatten(obj: Record<string, unknown> | undefined): { key: string; value: string }[] {
  if (!obj) return []
  return Object.entries(obj)
    .filter(([, v]) => v !== null && v !== undefined && typeof v !== 'object')
    .slice(0, 12)
    .map(([key, v]) => ({ key, value: String(v) }))
}

const sections = computed(() => {
  const m = props.metrics
  if (!m) return []
  return [
    { key: 'jvm', title: t('overview.tech.jvm'), rows: flatten(m.jvm) },
    { key: 'http', title: t('overview.tech.http'), rows: flatten(m.http) },
    { key: 'security', title: t('overview.tech.authFail'), rows: flatten(m.security) },
    { key: 'audit', title: t('overview.tech.audit'), rows: flatten(m.audit) },
    { key: 'system', title: 'System', rows: flatten(m.system) }
  ].filter((s) => s.rows.length > 0)
})
</script>

<template>
  <el-card class="tech-panel" shadow="never">
    <template #header>
      <span class="tech-title">{{ t('overview.tech.title') }}</span>
    </template>
    <div v-if="sections.length" class="tech-body">
      <el-collapse>
        <el-collapse-item v-for="s in sections" :key="s.key" :title="s.title" :name="s.key">
          <div v-for="row in s.rows" :key="row.key" class="tech-row">
            <span class="tech-key">{{ row.key }}</span>
            <span class="tech-value">{{ row.value }}</span>
          </div>
        </el-collapse-item>
      </el-collapse>
    </div>
    <div v-else class="tech-empty">{{ t('overview.tech.unavailable') }}</div>
  </el-card>
</template>

<style scoped>
.tech-title {
  font-weight: 600;
  color: var(--ja-text-primary);
}

.tech-row {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 4px 8px;
  font-size: 13px;
  border-bottom: 1px solid var(--ja-border-lighter);
}

.tech-key {
  color: var(--ja-text-secondary);
}

.tech-value {
  color: var(--ja-text-primary);
  font-variant-numeric: tabular-nums;
}

.tech-empty {
  color: var(--ja-text-secondary);
  padding: 16px 8px;
}
</style>
