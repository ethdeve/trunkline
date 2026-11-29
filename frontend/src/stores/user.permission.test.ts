/**
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 */

/**
 * 固定权限矩阵的 hasPermission 判定单测（stores/user.ts）。
 *
 * 重点固化三项行为（其中「无逻辑角色 → 放行」是注释声明的可用性权衡：
 * 界面只做可见性，真实授权由后端 FixedRoleAccessPolicy 兜底——
 * 该行为曾被视为评审疑点，此处用测试钉死，防止后续被误「修复」为 fail-closed
 * 而导致企业侧 TENANT_ADMIN 等未映射角色的菜单整体消失）。
 */
import { describe, it, expect, vi, beforeAll, beforeEach } from 'vitest'

// 隔离重依赖：request 模块会拉 axios 拦截链，i18n 会加载全部语言包
vi.mock('@/utils/request', () => ({
  default: Object.assign(vi.fn(), {
    interceptors: { request: { use: vi.fn() }, response: { use: vi.fn() } }
  }),
  beginAuthTransition: vi.fn(),
  endAuthTransition: vi.fn()
}))
vi.mock('@/i18n', () => ({ i18n: { global: { t: (k: string) => k } } }))

import { setActivePinia, createPinia } from 'pinia'
import { useUserStore } from './user'

const b64 = (obj: unknown): string => Buffer.from(JSON.stringify(obj)).toString('base64')
const jwt = (payload: Record<string, unknown>): string => `h.${b64(payload)}.s`

beforeAll(() => {
  // node 环境（无 jsdom）下手装 localStorage 最小面
  const mem: Record<string, string> = {}
  vi.stubGlobal('localStorage', {
    getItem: (k: string) => mem[k] ?? null,
    setItem: (k: string, v: string) => { mem[k] = String(v) },
    removeItem: (k: string) => { delete mem[k] }
  })
})

describe('user store hasPermission（固定角色矩阵）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('USER 角色：self 码可见，admin 码不可见', () => {
    const s = useUserStore()
    s.setToken(jwt({ sub: 'alice', roles: ['USER'] }))
    expect(s.hasPermission('billing:self')).toBe(true)
    expect(s.hasPermission('system:accounts:manage')).toBe(false)
  })

  it('ADMIN 角色：admin 码可见', () => {
    const s = useUserStore()
    s.setToken(jwt({ sub: 'root', roles: ['ADMIN'] }))
    expect(s.hasPermission('system:accounts:manage')).toBe(true)
  })

  it('AUDITOR：只读白名单内可见，其余 fail-closed', () => {
    const s = useUserStore()
    s.setToken(jwt({ sub: 'auditor', roles: ['AUDITOR'] }))
    expect(s.hasPermission('monitoring:tokenusage:read')).toBe(true)
    expect(s.hasPermission('billing:self')).toBe(false)
    expect(s.hasPermission('config:instances:write')).toBe(false)
  })

  it('已知权衡（钉死）：无逻辑角色 → 放行所有码，可见性由后端兜底', () => {
    const s = useUserStore()
    s.setToken(jwt({ sub: 'mystery', roles: ['SOME_UNMAPPED_ROLE'] }))
    expect(s.hasPermission('system:accounts:manage')).toBe(true)
  })
})
