// @vitest-environment jsdom
import { describe, expect, it, beforeEach } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { resolveLandingRoute } from './landing'
import { useUserStore } from '@/stores/user'

/**
 * 平台总览批次 1：登录落地路由分流回归。
 *
 * 口径：ops/admin（JWT OPERATOR/ADMIN）落 /overview；员工与未登录落 /my-quota。
 * 这是 root redirect 与 Login.vue 两条登录分支共用的单一真源，e2e 对前端零覆盖，
 * 用单测守住「admin 登录第一屏落总览」这条验收口径。
 */
describe('resolveLandingRoute 登录分流', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
  })

  it('ADMIN → /overview', () => {
    const store = useUserStore()
    store.userInfo = { username: 'admin', roles: ['ADMIN'] }
    expect(resolveLandingRoute()).toBe('/overview')
  })

  it('OPERATOR(ops) → /overview', () => {
    const store = useUserStore()
    store.userInfo = { username: 'operator', roles: ['OPERATOR'] }
    expect(resolveLandingRoute()).toBe('/overview')
  })

  it('USER → /my-quota', () => {
    const store = useUserStore()
    store.userInfo = { username: 'user', roles: ['USER'] }
    expect(resolveLandingRoute()).toBe('/my-quota')
  })

  it('未登录（userInfo 为空）→ /my-quota（fail-closed）', () => {
    expect(resolveLandingRoute()).toBe('/my-quota')
  })

  it('未知角色 → /my-quota（不误放行）', () => {
    const store = useUserStore()
    store.userInfo = { username: 'x', roles: ['SOMETHING_UNKNOWN'] }
    expect(resolveLandingRoute()).toBe('/my-quota')
  })
})
