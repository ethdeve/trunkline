// @vitest-environment jsdom
import { describe, expect, it, vi } from 'vitest'

// format.ts 依赖 i18n 单例（locale 感知），本测试只覆盖 formatMoney 的金额逻辑；
// 用轻量 stub 避免拉起完整 i18n 初始化。
vi.mock('@/i18n', () => ({
  i18n: { global: { locale: { value: 'zh-CN' } } }
}))

import { formatMoney } from './format'

/**
 * 平台总览费用视图金额格式化回归：
 * - 未定价（null/undefined/空）→ 「—」，绝不显示 ¥0 冒充真实花费（O2 未定价≠¥0）；
 * - 小额保真：0 < 金额 < 0.01 保留 4 位，避免 ¥0.00 掩盖真实计量；
 * - 常规金额 2 位小数。
 */
describe('formatMoney 费用视图金额格式化', () => {
  it('未定价用量显示占位符，不显示 ¥0', () => {
    expect(formatMoney(null)).toBe('—')
    expect(formatMoney(undefined)).toBe('—')
    expect(formatMoney('')).toBe('—')
    expect(formatMoney('abc')).toBe('—')
  })

  it('小额保真：小于 0.01 的非零金额保留 4 位小数', () => {
    expect(formatMoney('0.0034')).toBe('¥0.0034')
    expect(formatMoney(0.0099)).toBe('¥0.0099')
  })

  it('常规金额保留 2 位小数', () => {
    expect(formatMoney('12.345')).toBe('¥12.35')
    expect(formatMoney('0')).toBe('¥0.00')
    expect(formatMoney(100)).toBe('¥100.00')
  })
})
