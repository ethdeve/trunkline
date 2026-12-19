/**
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

/**
 * OSS 基础价下沉（V21）前端门禁回归：
 * - basicPricing = billing || basicPricing（企业仓零改动，企业版行为逐字不变）；
 * - OSS features 带 edition=community → ensureLoaded 只请求一次（R26 缓存生效）；
 * - basicPricing 不误解锁 billing / enterpriseEdition。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'

const { getFeatures } = vi.hoisted(() => ({ getFeatures: vi.fn() }))
vi.mock('@/utils/request', () => ({
  default: Object.assign(vi.fn(), {
    get: getFeatures,
    interceptors: { request: { use: vi.fn() }, response: { use: vi.fn() } }
  })
}))

import { setActivePinia, createPinia } from 'pinia'
import { useEnterpriseStore } from './enterprise'

describe('enterprise store basicPricing 门禁（V21）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('OSS features：basicPricing=true、edition=community、不含 billing → 价表解锁、企业 UI 不误显', async () => {
    getFeatures.mockResolvedValue({
      data: { edition: 'community', basicPricing: true }
    })
    const store = useEnterpriseStore()
    await store.ensureLoaded()
    expect(store.basicPricing).toBe(true)
    expect(store.billing).toBe(false)
    expect(store.enterpriseEdition).toBe(false)
    expect(store.pricingAdvanced).toBe(false)
  })

  it('企业 features：仅 billing=true（无 basicPricing 键）→ OR 判据仍解锁，企业版逐字不变', async () => {
    getFeatures.mockResolvedValue({
      data: { edition: 'enterprise', billing: true, pricingAdvanced: true }
    })
    const store = useEnterpriseStore()
    await store.ensureLoaded()
    expect(store.basicPricing).toBe(true)
    expect(store.billing).toBe(true)
    expect(store.enterpriseEdition).toBe(true)
    expect(store.pricingAdvanced).toBe(true)
  })

  it('旧社区版 features：两键都缺 → 门禁关闭（不请求 /config/prices/catalog）', async () => {
    getFeatures.mockResolvedValue({ data: {} })
    const store = useEnterpriseStore()
    await store.ensureLoaded()
    expect(store.basicPricing).toBe(false)
    expect(store.loaded).toBe(false)
  })

  it('edition=community 使 ensureLoaded 缓存生效：二次调用不重发 features 请求', async () => {
    getFeatures.mockResolvedValue({
      data: { edition: 'community', basicPricing: true }
    })
    const store = useEnterpriseStore()
    await store.ensureLoaded()
    await store.ensureLoaded()
    expect(getFeatures).toHaveBeenCalledTimes(1)
  })
})
