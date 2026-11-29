/**
 * 登录落地路由解析（单一真源）。
 *
 * 背景：根路由 redirect、登录页密码登录、SSO 回调三处曾各自硬编码 '/my-quota'，
 * 新增平台总览后 admin/ops 第一屏应落 '/overview'，若只改 redirect 会造成
 * 「地址栏直接输 / 落总览、但登录成功仍落我的额度」的漂移。
 *
 * 约束（勿破坏）：
 * - 只 import store，不 import utils/auditPermissionConsistency.ts（它静态回指 router，形成环）。
 * - 不要在模块顶层调用 useUserStore()：router/index.ts 在模块求值期就跑 applyMenuPermissions，
 *   那时 pinia 尚未 install。useUserStore() 只在函数体内、导航发生时调用。
 * - 分流只用 JWT 派生的逻辑角色，不依赖 enterpriseStore（登录页的 enterprise.refresh() 未 await，
 *   那里读到的是匿名空快照）。
 */
import { useUserStore } from '@/stores/user'

export function resolveLandingRoute(): string {
  const user = useUserStore()
  // hasLogicalRoleOneOf 对未登录/未知角色返回 false（logicalRoles 为空 → some 恒 false），
  // 自然落 '/my-quota'，由既有登录守卫接管。
  return user.hasLogicalRoleOneOf(['ops', 'admin']) ? '/overview' : '/my-quota'
}
