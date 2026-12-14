/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */
import { describe, expect, it } from 'vitest'
import zh from '../../locales/zh-CN/globalSettings.json'
import en from '../../locales/en-US/globalSettings.json'

/**
 * 节降成本页 keyInfo 词条完整性回归（2026-12 用户反馈"全是启用没写清楚"）：
 *
 * keyInfo 的键是含点路径的字面键（如 `routing.enabled`），组件按整键直接索引、
 * 不走 vue-i18n 的嵌套解析——历史上曾误用 `t('...keyInfo.routing.enabled.name')`
 * 导致除无点键（classifier）外全部回落到"启用"。本测试锁定：
 * 1. keyInfo 存在且每个条目 name/desc 均为非空字符串（中英双语）；
 * 2. 字面键索引可得值（防再次改回嵌套路径解析）。
 */
describe('savings keyInfo completeness', () => {
  const paths = [
    // A 类 4
    'governance.kill-switch.feature',
    'routing.enabled',
    'fallback.price-guard.enabled',
    'capability-floor.enabled',
    // B 类（页面白名单 4）
    'cache.semantic.threshold-high',
    'cache.semantic.threshold-low',
    'guard.min-saving-ratio',
    'governance.budget.threshold-percent',
    // C 类 21
    'cache.semantic.enabled',
    'classifier',
    'governance.anomaly-detection.enabled',
    'governance.cost-preflight.enabled',
    'governance.task-attribution.enabled',
    'output.max-tokens-by-task.{task}',
    'output.max-tokens-by-task.enabled',
    'output.schema-validation.enabled',
    'prompt-cache.enabled',
    'provider-price-routing.enabled',
    'governance.bill.price-table-version',
    'governance.downgrade-notice.enabled',
    'governance.health-first.enabled',
    'governance.inflight-dedup.enabled',
    'governance.input-compression.enabled',
    'governance.price-tag.enabled',
    'governance.saving-attribution.enabled',
    'governance.session-boundary.enabled',
    'governance.showback.enabled',
    'governance.health-first.drop-params.enabled',
    'governance.batch.enabled'
  ]

  for (const [name, dict] of [['zh-CN', zh], ['en-US', en]] as const) {
    const keyInfo = (dict as { globalSettings: { savings: { keyInfo?: Record<string, { name?: string; desc?: string }> } } })
      .globalSettings?.savings?.keyInfo

    it(`${name}: keyInfo exists with all 29 paths having non-empty name & desc`, () => {
      expect(keyInfo).toBeDefined()
      for (const p of paths) {
        const entry = (keyInfo as Record<string, { name?: string; desc?: string }>)[p]
        expect(entry, `missing keyInfo entry: ${p}`).toBeDefined()
        expect(entry.name?.trim(), `empty name: ${p}`).toBeTruthy()
        expect(entry.desc?.trim(), `empty desc: ${p}`).toBeTruthy()
      }
      expect(Object.keys(keyInfo as object)).toHaveLength(paths.length)
    })
  }

  it('killSwitch 三态词条完整（中英）', () => {
    for (const dict of [zh, en]) {
      const ks = (dict as { globalSettings: { savings: { killSwitch?: Record<string, string> } } })
        .globalSettings?.savings?.killSwitch
      for (const k of ['live', 'liveDesc', 'humanOnly', 'humanOnlyDesc', 'halted', 'haltedDesc']) {
        expect(ks?.[k]?.trim(), `killSwitch.${k}`).toBeTruthy()
      }
    }
  })
})
