// @vitest-environment jsdom
import { describe, expect, it, beforeEach } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { resolveLandingRoute } from './landing'
import { useUserStore } from '@/stores/user'

/**
 * 阶段 R 批次 R1：登录落地路由分流回归（可见性收紧平台超管，设计 v2.1）。
 *
 * 口径：平台超管（扁平 ADMIN / {t:"*",r:"ADMIN"}）→ /overview；
 * 租户级 ADMIN（{t:"t1",r:"ADMIN"}）与 ops → /team；员工与未登录 → /my-quota。
 * 这是 root redirect、Login.vue 两条登录分支共用的单一真源，e2e 对前端零覆盖，
 * 用单测守住「超管第一屏落总览、租户级 ADMIN 不越权」这条验收口径。
 *
 * isGlobalAdmin 读的是 JWT tenantRoles claim（stores/user.ts:98），故用例须造真 token。
 */

/** 造最小 JWT（header.payload.signature，payload 为 base64 JSON） */
function makeJwt(payload: Record<string, unknown>): string {
  const b64 = (obj: unknown) => btoa(JSON.stringify(obj))
  return `${b64({ alg: 'HS256' })}.${b64(payload)}.sig`
}

describe('resolveLandingRoute 登录分流（平台超管口径）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
  })

  it('扁平 ADMIN（无 tenantRoles claim，社区版/旧令牌）→ /overview', () => {
    const store = useUserStore()
    store.setToken(makeJwt({ sub: 'admin', roles: ['ADMIN'] }))
    expect(resolveLandingRoute()).toBe('/overview')
  })

  it('通配超管 {t:"*",r:"ADMIN"} → /overview', () => {
    const store = useUserStore()
    store.setToken(
      makeJwt({ sub: 'root', roles: ['ADMIN'], tenantRoles: [{ t: '*', r: 'ADMIN' }] })
    )
    expect(resolveLandingRoute()).toBe('/overview')
  })

  it('租户级 ADMIN {t:"t1",r:"ADMIN"} → /team（不越权进总览）', () => {
    const store = useUserStore()
    store.setToken(
      makeJwt({ sub: 't1admin', roles: ['ADMIN'], tenantRoles: [{ t: 't1', r: 'ADMIN' }] })
    )
    expect(resolveLandingRoute()).toBe('/team')
  })

  it('OPERATOR(ops) → /team（v2.0 收紧：ops 不再落总览）', () => {
    const store = useUserStore()
    store.setToken(makeJwt({ sub: 'operator', roles: ['OPERATOR'] }))
    expect(resolveLandingRoute()).toBe('/team')
  })

  it('USER → /my-quota', () => {
    const store = useUserStore()
    store.setToken(makeJwt({ sub: 'user', roles: ['USER'] }))
    expect(resolveLandingRoute()).toBe('/my-quota')
  })

  it('未登录（无 token）→ /my-quota（fail-closed）', () => {
    expect(resolveLandingRoute()).toBe('/my-quota')
  })

  it('未知角色 → /my-quota（不误放行）', () => {
    const store = useUserStore()
    store.setToken(makeJwt({ sub: 'x', roles: ['SOMETHING_UNKNOWN'] }))
    expect(resolveLandingRoute()).toBe('/my-quota')
  })
})
