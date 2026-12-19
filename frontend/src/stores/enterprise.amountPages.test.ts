/**
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

/**
 * OSS 基础价下沉（V21）金额展示页门禁回归：
 * 价格下沉 OSS 后，金额统计页（账单/团队用量/额度/密钥估算）的口径应从
 * billing（企业计费功能位）切到 basicPricing（billing || basicPricing），
 * 否则 OSS 有价却仍按 Token 口径展示、金额统计永远出不来。
 *
 * 本测试用源码静态断言钉死不变式：金额页判据必须是 basicPricing，
 * 且不得残留 enterpriseStore.billing（企业端点依赖页除外）。
 */
import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'

const src = (rel: string): string => readFileSync(resolve(__dirname, '..', rel), 'utf-8')

describe('金额展示页判据（V21 下沉后应显示金额）', () => {
  const amountPages = [
    'views/my/MyBillsView.vue',
    'views/team/TeamUsageView.vue',
    'views/my/MyQuotaView.vue',
    'views/my/MyKeysView.vue',
    'views/security/ApiKeyManagement.vue'
  ]

  for (const page of amountPages) {
    it(`${page} 金额判据用 basicPricing，无残留 enterpriseStore.billing`, () => {
      const code = src(page)
      expect(code).toContain('enterpriseStore.basicPricing')
      expect(code).not.toContain('enterpriseStore.billing')
    })
  }

  it('企业端点依赖页保持 billing 门控（租户卡/价格同步，OSS 无对应端点不能误开）', () => {
    expect(src('views/overview/OverviewView.vue')).toContain('enterpriseStore.billing')
    expect(src('views/providers/ProviderConsoleView.vue')).toContain('enterpriseStore.billing')
  })
})
