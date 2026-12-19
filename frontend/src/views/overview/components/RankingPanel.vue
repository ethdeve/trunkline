<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->
<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { UserStats } from '@/types/tokenUsage'
import type { TenantUsageRow } from '@/api/overview'
import { formatMoney } from '@/utils/format'

/**
 * 月度排行三卡（区块 D 的一部分，2026-11-29 用户拍板）：
 * - 用户 Top5：statistics.byUser 明文 userId，按 Token 降序（API Key 调用的 userId
 *   即密钥持有人——TokenUsageRecorder v3.5 语义，所以无需 keys API 二段 join）。
 * - 部门排行：userId → jwt_accounts.department 汇总（密钥→持有人→部门链在用量侧
 *   已由 recorder 完成），空/未匹配 department 归「未分配」。
 * - 租户 Top5：企业 usage/overview（按密钥归属租户汇总），企业版 billing + 多租户
 *   才显示，金额列为主排序维度（¥，企业内部成本测算口径）；tenants=null 时整卡隐藏。
 */
export interface DeptUsageRow {
  /** 部门名；null = 未分配（组件内翻译） */
  name: string | null
  tokens: number
  /** 部门已定价金额（¥，两位小数字符串）；null=无已定价用量 */
  cost?: string | null
  calls: number
  /** 该部门有用量的成员数 */
  users: number
}

const props = defineProps<{
  topUsers: UserStats[]
  depts: DeptUsageRow[]
  /** null=不显示租户卡（非企业版/未开 billing/端点失败）；[]=显示空态 */
  tenants: TenantUsageRow[] | null
  /** 全局统计口径；cost 时用户/部门卡主值显示金额 */
  metric?: 'token' | 'cost'
}>()

const { t } = useI18n()

/**
 * 栅格：启用多租户（租户卡可见）时三卡同排 3:3:3（24 栅格各占 8）；
 * 未启用时用户/部门两卡 5:5 等宽（各占 12）。窄屏 xs 仍整行堆叠。
 */
const cardSpan = computed(() => (props.tenants !== null ? 8 : 12))

/** 大数缩写（与 UsageCharts / TeamUsageView 的 formatCompact 同口径） */
function formatCompact(value: number): string {
  if (!Number.isFinite(value)) return '0'
  if (Math.abs(value) >= 1e9) return `${(value / 1e9).toFixed(1)}B`
  if (Math.abs(value) >= 1e6) return `${(value / 1e6).toFixed(1)}M`
  if (Math.abs(value) >= 1e3) return `${(value / 1e3).toFixed(1)}K`
  return String(value)
}

const rankClass = (i: number) => (i === 0 ? 'rk-gold' : i === 1 ? 'rk-silver' : i === 2 ? 'rk-bronze' : '')

const isCost = computed<boolean>(() => props.metric === 'cost')
const money = formatMoney
</script>

<template>
  <el-row :gutter="12" class="ranking-row">
    <!-- 1. 用户用量 Top5（明文，全平台） -->
    <el-col :xs="24" :md="cardSpan">
      <el-card class="rank-card" shadow="never">
        <template #header>
          <span class="rk-title">{{ t('overview.rank.users') }}</span>
        </template>
        <div v-if="topUsers.length" class="rk-list">
          <div v-for="(u, i) in topUsers" :key="u.userId" class="rk-item">
            <span class="rk-idx" :class="rankClass(i)">{{ i + 1 }}</span>
            <span class="rk-name" :title="u.userId">{{ u.userId }}</span>
            <span class="rk-vals">
              <span class="rk-main" :class="{ 'rk-money': isCost }">{{ isCost ? money(u.cost) : formatCompact(u.totalTokens) }}</span>
              <span class="rk-sub">{{ t('overview.rank.callsN', { n: u.requestCount }) }}</span>
            </span>
          </div>
        </div>
        <div v-else class="rk-empty">{{ t('overview.rank.empty') }}</div>
      </el-card>
    </el-col>

    <!-- 2. 部门用量排行（密钥→持有人→部门汇总） -->
    <el-col :xs="24" :md="cardSpan">
      <el-card class="rank-card" shadow="never">
        <template #header>
          <span class="rk-title">{{ t('overview.rank.depts') }}</span>
        </template>
        <div v-if="depts.length" class="rk-list">
          <div v-for="(d, i) in depts" :key="d.name ?? '__unassigned'" class="rk-item">
            <span class="rk-idx" :class="rankClass(i)">{{ i + 1 }}</span>
            <span class="rk-name" :title="d.name ?? ''">
              {{ d.name ?? t('overview.rank.deptUnassigned') }}
            </span>
            <span class="rk-vals">
              <span class="rk-main" :class="{ 'rk-money': isCost }">{{ isCost ? money(d.cost) : formatCompact(d.tokens) }}</span>
              <span class="rk-sub">{{ t('overview.rank.usersN', { n: d.users }) }}</span>
            </span>
          </div>
        </div>
        <div v-else class="rk-empty">{{ t('overview.rank.empty') }}</div>
      </el-card>
    </el-col>

    <!-- 3. 租户用量 Top5（企业版 billing + 多租户；金额=内部成本测算口径） -->
    <el-col v-if="tenants !== null" :xs="24" :md="cardSpan">
      <el-card class="rank-card" shadow="never">
        <template #header>
          <span class="rk-title">{{ t('overview.rank.tenants') }}</span>
        </template>
        <div v-if="tenants.length" class="rk-list">
          <div v-for="(tn, i) in tenants" :key="tn.tenantId" class="rk-item">
            <span class="rk-idx" :class="rankClass(i)">{{ i + 1 }}</span>
            <span class="rk-name" :title="tn.displayName || tn.tenantId">
              {{ tn.displayName || tn.tenantId }}
            </span>
            <span class="rk-vals">
              <span class="rk-main rk-money">{{ money(tn.cost) }}</span>
              <span class="rk-sub">{{ formatCompact(tn.totalTokens) }}</span>
            </span>
          </div>
        </div>
        <div v-else class="rk-empty">{{ t('overview.rank.empty') }}</div>
      </el-card>
    </el-col>
  </el-row>
</template>

<style scoped>
.ranking-row {
  margin-bottom: -4px;
}
.rank-card :deep(.el-card__body) {
  padding: 8px 16px;
}
.rk-title {
  font-size: 14px;
  font-weight: 600;
}
.rk-list {
  display: flex;
  flex-direction: column;
}
.rk-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 0;
  border-bottom: 1px solid var(--el-border-color-lighter, #ebeef5);
}
.rk-item:last-child {
  border-bottom: none;
}
.rk-idx {
  flex: 0 0 20px;
  height: 20px;
  line-height: 20px;
  text-align: center;
  border-radius: 50%;
  font-size: 12px;
  background: var(--el-fill-color, #f0f2f5);
  color: var(--el-text-color-secondary, #909399);
}
.rk-gold {
  background: var(--el-color-warning-light-7, #fdf6ec);
  color: var(--el-color-warning, #e6a23c);
}
.rk-silver {
  background: var(--el-fill-color-darker, #e9e9eb);
  color: var(--el-text-color-regular, #606266);
}
.rk-bronze {
  background: var(--el-color-danger-light-9, #fef0f0);
  color: var(--el-color-danger-light-3, #f89898);
}
.rk-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  color: var(--el-text-color-primary, #303133);
}
.rk-vals {
  flex: 0 0 auto;
  text-align: right;
  display: flex;
  flex-direction: column;
  line-height: 1.3;
}
.rk-main {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary, #303133);
  font-variant-numeric: tabular-nums;
}
.rk-money {
  color: var(--el-color-success, #67c23a);
}
.rk-sub {
  font-size: 12px;
  color: var(--el-text-color-secondary, #909399);
}
.rk-empty {
  color: var(--el-text-color-secondary, #909399);
  font-size: 13px;
  text-align: center;
  padding: 18px 0;
}
</style>
