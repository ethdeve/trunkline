/**
 * Trunkline Console 路由表 + RBAC 守卫（一期骨架）
 *
 * - 一期真实页面 2 个（总览/快速开始占位），其余 8 项 comingSoon 占位，
 *   菜单树一次写全（config/menu.ts），二期起只增组件不改配置
 * - 守卫逻辑收编自旧台：认证 → token 过期 → 权限码（meta.permissions 需全部拥有，ADMIN 恒通过）
 * - 【2026-11-10 全站双语】meta.title 一律为 i18n key（locales 下各语言的 nav.json）。
 *   ConsoleLayout 面包屑与浏览器标题都经 t() 解析，后者额外监听全局 locale，
 *   保证只切语言、不跳路由时浏览器标签标题也会跟着变。
 */
import { watch } from 'vue'
import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useEnterpriseStore } from '@/stores/enterprise'
import { useTenantStore } from '@/stores/tenant'
import { menuGroups, flattenMenuItems, ENTERPRISE_ONLY_PATHS, type LogicalRole } from '@/config/menu'
import { i18n } from '@/i18n'
import { probeSetupGate } from '@/api/setup'
import { resolveLandingRoute } from '@/utils/landing'
import ConsoleLayout from '@/layouts/ConsoleLayout.vue'
import BlankLayout from '@/layouts/BlankLayout.vue'

/** 解析 JWT exp（秒），过期返回 true；非 JWT 格式视为不过期（与旧台语义一致） */
function isTokenExpired(token: string): boolean {
  try {
    const payload = JSON.parse(atob(token.split('.')[1]))
    if (typeof payload.exp === 'number') {
      return payload.exp * 1000 < Date.now()
    }
    return false
  } catch {
    return false
  }
}

/**
 * 路由表（导出供 P0-K 权限一致性巡检使用，见 utils/auditPermissionConsistency.ts）。
 */
export const routes: RouteRecordRaw[] = [
  {
    // 【2026-11-10 首启初始化】部署后若尚未创建管理员，守卫会把任意路由引导到这里。
    // 与 /login 同级、同样走 BlankLayout（全屏向导，不套控制台侧边栏）。
    path: '/init',
    component: BlankLayout,
    children: [
      {
        path: '',
        name: 'setup',
        component: () => import('@/views/setup/SetupWizard.vue'),
        meta: { public: true, title: 'setup.title' }
      }
    ]
  },
  {
    path: '/login',
    component: BlankLayout,
    children: [
      {
        path: '',
        name: 'login',
        component: () => import('@/views/login/Login.vue'),
        meta: { public: true }
      }
    ]
  },
  {
    path: '/',
    component: ConsoleLayout,
    // 【平台总览】ops/admin 第一屏落总览，员工仍落我的额度；统一走 landing.ts 避免漂移。
    redirect: () => resolveLandingRoute(),
    children: [
      // 【平台总览】团队组首屏：平台正常吗、用了多少、有什么要处理（阶段 1 OSS 全量）。
      // meta.tenantScoped=false 只是 UI 徽章开关，拦截器仍注入 X-Tenant-Id，
      // COMPANY = 当前租户内全公司，文案禁写「跨租户/全平台」。
      {
        path: 'overview',
        name: 'overview',
        component: () => import('@/views/overview/OverviewView.vue'),
        meta: { title: 'nav.platformOverview.title', defaultGroup: 'team', tenantScoped: false }
      },
      // ---- 二期接入链路 ----
      {
        // 【P0-0 已下线】B 套「接入模型」(/models) —— 其「价格与额度」tab 是纯 mock：
        // 7 条硬编码假数据、保存只关弹窗不写库，页面却写着「改完立即生效」。
        // 属"会骗人"页面，已随 P0-0 移出代码库（frontend/src/views/models/ModelPricing.vue）。
        // 现统一收敛到 A 套「接入管理」(/providers)，本路由仅保留重定向以承接
        // 历史链接与深链。
        // 【2026-11-02】A 套的「价格与额度」与「已接入模型」两表已合并为「模型配置」
        // （tab key = models），旧的 pricing / instances 一律映射到 models。
        path: 'models',
        redirect: to => {
          const tab = (to.query.tab as string) || ''
          const query = { ...to.query }
          const tabByLegacy: Record<string, string> = {
            providers: 'providers',
            models: 'models',
            pricing: 'models',
            instances: 'models'
          }
          query.tab = tabByLegacy[tab] || 'providers'
          return { path: '/providers', query }
        }
      },
      {
        path: 'model-categories',
        name: 'model-categories',
        component: () => import('@/views/config/ServiceManagement.vue'),
        meta: { title: 'nav.pages.modelCategories' }
      },
      {
        path: 'model-pools',
        name: 'model-pools',
        component: () => import('@/views/config/pools/PoolManagement.vue'),
        meta: { title: 'nav.modelPools.title' }
      },
      {
        // v0.2.0: 模型能力档案（静态画像浏览/筛选），运维配置参考数据
        path: 'model-capabilities',
        name: 'model-capabilities',
        component: () => import('@/views/config/ModelCapabilityProfilesView.vue'),
        meta: { title: 'nav.modelCapabilities.title' }
      },
      {
        // v0.2.0: 旧场景向导链接保留为重定向——入口已收进虚拟模型池页「按场景创建」按钮
        path: 'scenarios',
        redirect: { path: '/model-pools', query: { create: 'scenario' } }
      },
      {
        // 傻瓜式快速接入向导：选服务商 → 填密钥 → 导入模型 → 自动建分组+测试密钥+复制 curl
        path: 'quick-start',
        name: 'quick-start',
        component: () => import('@/views/tools/QuickStartWizard.vue'),
        // 向导会写入供应商 / 模型分组 / 调用密钥，属运维配置动作：仅运维与管理员可用。
        // USER 直访由 beforeEach 按 meta.roles 拦到 /403（与内置帮助文档同一套口径）。
        meta: { title: 'nav.pages.quickStartWizard', roles: ['ops', 'admin'] as LogicalRole[] }
      },
      {
        path: 'protocol-adapters',
        name: 'protocol-adapters',
        component: () => import('@/views/config/AdapterManagement.vue'),
        meta: { title: 'nav.pages.protocolAdapters' }
      },
      {
        path: 'playground',
        name: 'playground',
        component: () => import('@/views/playground/PlaygroundView.vue'),
        meta: { title: 'nav.playground.title' }
      },
      {
        path: 'keys',
        name: 'keys',
        component: () => import('@/views/security/KeysView.vue'),
        meta: { title: 'nav.pages.keyManagement' }
      },
      {
        // 接入指南不占菜单（定稿）：顶栏帮助图标 + 向导第 3 步两处入口
        path: 'guide',
        name: 'guide',
        component: () => import('@/views/tools/GuideView.vue'),
        meta: { public: false, title: 'nav.pages.integrationGuide' }
      },
      {
        // 内置帮助文档（后端 resources/docs 提供 md 原文，前端渲染）
        // 【2026-11-10 用户决策】仅运维/管理员可见；普通用户的上手路径是 /guide（接入指南）
        // 与「快速上手」菜单页。roles 由下方守卫对非菜单路由统一判定，越权跳 403。
        path: 'docs',
        name: 'docs',
        component: () => import('@/views/docs/DocView.vue'),
        meta: { public: false, title: 'nav.pages.helpDocs', roles: ['ops', 'admin'] as LogicalRole[] }
      },
      // ---- 三期观测 ----
      {
        path: 'observe',
        name: 'observe',
        component: () => import('@/views/observe/ObserveView.vue'),
        meta: { title: 'nav.pages.observeCenter' }
      },
      {
        // 【2026-11-05】「调用详情」菜单已下线，内容并入「调用观测」(/observability)：
          //   - 调用列表 tab 与调用历史重叠 → 调用历史点 Trace ID 打开追踪详情抽屉
          //   - 调用分析 → 调用观测页 tab（analysis）
          //   - 高级：追踪管理 → 调用观测页权限折叠面板（tracing:config:manage）
          //   - 【2026-11-06】原「高级查询」tab 已移除，深链 tab=search 回落到 history
        // 本路由仅保留重定向承接历史链接与深链（tab 名映射）。
        path: 'tracing',
        redirect: to => {
          const tab = (to.query.tab as string) || ''
          const query = { ...to.query }
          const tabByLegacy: Record<string, string> = {
            list: 'history',
            dashboard: 'analysis',
            search: 'history'
          }
          if (tabByLegacy[tab]) query.tab = tabByLegacy[tab]
          else delete query.tab
          return { path: '/observability', query }
        }
      },
      // ---- 四期治理与系统 ----
      {
        path: 'strategy',
        name: 'strategy',
        component: () => import('@/views/strategy/StrategyView.vue'),
        meta: { title: 'nav.routingRules.title', tenantScoped: false }
      },
      {
        path: 'quota',
        name: 'quota',
        component: () => import('@/views/strategy/QuotaView.vue'),
        meta: { title: 'nav.pages.usageQuota' }
      },
      {
        // 旧入口 /settings → 按深度链参数重定向到对应分组路径（menu.ts 已拆 4 个菜单项）
        path: 'settings',
        redirect: to => {
          const tab = (to.query.tab as string) || ''
          const query = { ...to.query }
          delete query.tab
          const pathByTab: Record<string, string> = {
            // 新分组名
            access: 'settings/accounts',
            modelConfig: 'settings/model-config',
            auditVersions: 'settings/audit-versions',
            monitoring: 'settings/monitoring',
            tenants: 'settings/tenants',
            enterprise: 'settings/enterprise',
            // 旧 tab 名（SettingsView 历史深链）
            accounts: 'settings/accounts',
            permissions: 'settings/accounts',
            providerTemplates: 'settings/model-config',
            modelCategories: 'settings/model-config',
            protocolAdapters: 'settings/model-config',
            audit: 'settings/audit-versions',
            versions: 'settings/audit-versions',
            persistence: 'settings/monitoring'
          }
          return { path: `/${  pathByTab[tab] || 'settings/accounts'}`, query }
        }
      },
      {
        path: 'settings/accounts',
        name: 'settings-accounts',
        component: () => import('@/views/settings/SettingsView.vue'),
        meta: { title: 'nav.accounts.title', defaultGroup: 'access', tenantScoped: false }
      },
      {
        path: 'settings/model-config',
        name: 'settings-model-config',
        component: () => import('@/views/settings/SettingsView.vue'),
        meta: { title: 'nav.modelConfig.title', defaultGroup: 'modelConfig', tenantScoped: false }
      },
      {
        path: 'settings/audit-versions',
        name: 'settings-audit-versions',
        component: () => import('@/views/settings/SettingsView.vue'),
        meta: { title: 'nav.auditVersions.title', defaultGroup: 'auditVersions', tenantScoped: false }
      },
      {
        path: 'settings/monitoring',
        name: 'settings-monitoring',
        component: () => import('@/views/settings/SettingsView.vue'),
        meta: { title: 'nav.statusMonitoring.title', defaultGroup: 'monitoring', tenantScoped: false }
      },
      {
        path: 'settings/tenants',
        name: 'settings-tenants',
        component: () => import('@/views/settings/SettingsView.vue'),
        meta: { title: 'nav.tenants.title', defaultGroup: 'tenants', tenantScoped: false }
      },
      {
        path: 'settings/enterprise',
        name: 'settings-enterprise',
        component: () => import('@/views/settings/SettingsView.vue'),
        meta: { title: 'nav.enterpriseAdmin.title', defaultGroup: 'enterprise', tenantScoped: false }
      },
      {
        // 企业用量总览：不再占左侧独立菜单项，作为「企业管理」页的用量 tab 存在。
        // 本路由作为深链/旧书签入口保留，走非菜单路由的 meta.permissions 判定，
        // 以保留 AUDITOR 靠 enterprise:usage:read 放行的二维权限（菜单路由那边是 admin 角色）。
        // 承载页仍是 SettingsView，由 STANDALONE_SUB_BY_PATH 锁定到 usage 子页（不带企业管理 tab 栏）。
        path: 'settings/enterprise/usage',
        name: 'settings-enterprise-usage',
        component: () => import('@/views/settings/SettingsView.vue'),
        // 跨租户汇总页本身不随当前租户切换 → 全局页，显示徽章
        meta: {
          title: 'nav.usageOverview.title',
          permissions: ['enterprise:usage:read'],
          tenantScoped: false
        }
      },
      {
        // v3.5 Trunkline：网关级默认配置的集中入口
        // （记录治理 / 负载均衡默认策略 / 熔断阈值 / 用量配额）
        path: 'settings/global',
        name: 'settings-global',
        component: () => import('@/views/settings/GlobalSettingsView.vue'),
        meta: { title: 'nav.globalConfig.title', tenantScoped: false }
      },
      // ---- v3.5 四组菜单新增路由 ----
      {
        // 「我的额度」：员工版额度首页（v3.5 Trunkline UI 改造，按原型实现）
        // 与技术治理台的 /overview 并存——本页只讲「我的额度、我的密钥、我的账单」
        path: 'my-quota',
        name: 'my-quota',
        component: () => import('@/views/my/MyQuotaView.vue'),
        meta: { title: 'nav.myQuota.title' }
      },
      {
        path: 'my-keys',
        name: 'my-keys',
        component: () => import('@/views/my/MyKeysView.vue'),
        meta: { title: 'nav.myKeys.title' }
      },
      {
        path: 'my-bills',
        name: 'my-bills',
        component: () => import('@/views/my/MyBillsView.vue'),
        meta: { title: 'nav.myBills.title' }
      },
      {
        path: 'team',
        name: 'team',
        component: () => import('@/views/team/TeamUsageView.vue'),
        meta: { title: 'nav.teamUsage.title' }
      },
      {
        path: 'quickstart',
        name: 'quickstart',
        component: () => import('@/views/my/QuickstartView.vue'),
        meta: { title: 'nav.quickstart.title' }
      },
      {
        // 接入管理：接厂商 + 价格与额度（v3.5 原型化）
        path: 'providers',
        name: 'providers',
        component: () => import('@/views/providers/ProviderConsoleView.vue'),
        meta: { title: 'nav.providers.title', tenantScoped: false }
      },
      {
        // 全部密钥：复用既有密钥管理视图（管理员视角）
        path: 'all-keys',
        name: 'all-keys',
        component: () => import('@/views/security/KeysView.vue'),
        meta: { title: 'nav.allKeys.title' }
      },
      {
        // 调用观测：复用既有观测中心（后续瘦身为「仅调用历史列表」）
        path: 'observability',
        name: 'observability',
        component: () => import('@/views/observe/ObserveView.vue'),
        meta: { title: 'nav.observability.title' }
      },
      {
        // P0-B 撞墙页：无权限访问时落地这里。
        // 刻意不声明 meta.permissions —— 否则会被守卫自己拦下形成死循环。
        // 放在 ConsoleLayout 内而非独立布局：用户仍能看到侧边栏，有别的出口可选。
        path: '403',
        name: 'forbidden',
        component: () => import('@/views/system/ForbiddenView.vue'),
        meta: { title: 'nav.pages.forbidden' }
      }
    ]
  },
  // 兜底：未匹配路由按角色分流（v1.2 定死，避免 admin 输错 URL 落回我的额度）
  { path: '/:pathMatch(.*)*', redirect: () => resolveLandingRoute() }
]

/**
 * P0-K：把菜单的 permission 派生到路由的 meta.permissions。
 *
 * <p><b>为什么</b>：此前路由 meta.permissions 与菜单 permission 是<b>两份独立声明</b>，
 * 靠人工保持一致。实测已有 6 处漂移：/all-keys /observability /providers /team /quickstart
 * 的路由没声明权限（其中 /all-keys 是「管理员视角的所有员工密钥」，真的没保护）。
 * 守卫之所以还能拦住，是因为它对菜单命中的路由以菜单配置为准 ——
 * 但这是巧合，不是设计。</p>
 *
 * <p><b>修法</b>：菜单 config/menu.ts 的 permission 成为<b>唯一权威</b>。
 * 路由表里手写的 meta.permissions 全部删除，改为在此处按绝对路径反查菜单项并注入。
 * 菜单加了新权限码，路由自动跟着变，不可能再漂移。</p>
 */
function applyMenuPermissions(routeList: RouteRecordRaw[], parentPath = ''): void {
  for (const route of routeList) {
    if (route.children?.length) {
      applyMenuPermissions(route.children, route.path === '/' ? '' : `${parentPath  }/${  route.path.replace(/^\//, '')}`)
    }
    // 绝对路径：父路径 + 自身相对路径
    const absolute = route.path.startsWith('/')
      ? route.path
      : (parentPath ? `${parentPath  }/${  route.path.replace(/^\//, '')}` : `/${  route.path.replace(/^\//, '')}`)
    const menuItem = flattenMenuItems().find(c => c.path === absolute)
    if (menuItem?.permission) {
      route.meta = { ...(route.meta || {}), permissions: [menuItem.permission] }
    } else if (route.meta?.permissions) {
      // 菜单里没有该路径 → 保留路由自身的声明（非菜单路由，如 /guide /docs）
      // （本次改造已把手写的 permissions 全删，故此分支当前不会命中）
    }
  }
}

applyMenuPermissions(routes as RouteRecordRaw[])

const router = createRouter({
  // BASE_URL 由 vite base 注入：dev 为 '/'，jar 构建为 '/admin/'，与部署路径保持一致
  history: createWebHistory(import.meta.env.BASE_URL),
  routes
})

router.beforeEach(async (to) => {
  const userStore = useUserStore()

  // 【2026-11-10 首启初始化闸门】必须放在所有分支之前：
  // 未创建首个管理员时，除 /init 向导外一律引导过去；已初始化却访问 /init 则回登录页。
  // 探测失败（后端抖动 / 网络异常）时「放行」而非锁死，避免把用户困在 /init 死循环；
  // 真正的安全边界在后端——一旦有管理员，/api/setup/datasource 与 /admin 都会返回 409。
  let setupInitialized = true
  try {
    setupInitialized = (await probeSetupGate()).initialized
  } catch (e) {
    console.warn('[setup] 初始化状态探测失败，按已初始化放行', e)
  }
  if (!setupInitialized) {
    // 库中没有任何管理员，浏览器里残留的 token 必然已失效（如开发库重置后未清缓存）。
    // 在此清掉，避免向导创建完管理员后被陈旧 token 误判为「已登录」跳过登录页。
    if (userStore.isAuthenticated()) userStore.clearToken()
    return to.name === 'setup' ? true : { name: 'setup' }
  }
  if (to.name === 'setup') {
    // 已初始化：向导不再需要。已登录直达控制台，否则回登录页。
    return userStore.isAuthenticated() ? { name: 'my-quota' } : { name: 'login' }
  }

  if (to.meta.public) {
    // 已登录访问登录页 → 直达总览
    if (userStore.isAuthenticated()) return { name: 'my-quota' }
    return true
  }

  if (!userStore.isAuthenticated()) {
    return { name: 'login' }
  }

  const token = localStorage.getItem('admin_token')
  if (token && isTokenExpired(token)) {
    userStore.clearToken()
    return { name: 'login' }
  }

  // 【企业专属路由拦截 = 灰态锁的路由层兜底】
  // 菜单/子页签/命令面板在社区版把企业专属项显示为灰态锁（可见但不可进入）。
  // 这里拦住手输 URL / 旧书签绕过：社区版访问租户管理 / 企业管理时重定向回首页，
  // 与侧栏灰态锁「点击不进入」的语义一致。功能位探测幂等（已加载直接复用）。
  // 注意：探测失败按「社区版」fail-closed 拦截（误拦比误显未授权企业页更安全）。
  if (ENTERPRISE_ONLY_PATHS.includes(to.path)) {
    const enterprise = useEnterpriseStore()
    await enterprise.ensureLoaded()
    if (!enterprise.enterpriseEdition) {
      return { name: 'my-quota' }
    }
  }

  // 菜单项权威可见性（含 roles 逻辑角色）：菜单项存在时以菜单配置为准
  const menuItem = menuGroups.flatMap(g => g.children).find(c => c.path === to.path)
  if (menuItem) {
    // P0-B：撞墙不再静默跳「我的额度」——跳 403 页并带上被拦路径与缺失权限，
    // 让用户知道「被拦的是哪个页面 / 缺什么 / 找谁开」，而不是以为系统坏了。
    if (menuItem.permission && !userStore.hasPermission(menuItem.permission)) {
      return {
        path: '/403',
        query: { from: to.path, missing: menuItem.permission }
      }
    }
    if (menuItem.roles && !userStore.hasLogicalRoleOneOf(menuItem.roles)) {
      return {
        path: '/403',
        query: { from: to.path, role: menuItem.roles.join(',') }
      }
    }
    // 平台超管专属项（租户管理）：租户级 {t:"t1",r:"ADMIN"} 扁平也是 admin、能过上面的 roles，
    // 这里按全局作用域再收一层，防手输 URL 直进。与菜单过滤、后端 PLATFORM 判定三处同口径。
    if (menuItem.requireGlobalAdmin && !userStore.isGlobalAdmin) {
      return {
        path: '/403',
        query: { from: to.path, role: 'PLATFORM_ADMIN' }
      }
    }
    // P1 租户数门槛：手输 /settings/enterprise/usage 时按真实活跃租户数兜底，
    // 与侧栏隐藏口径一致；N<2 回我的额度，不落到一张空汇总表。
    if (menuItem.minTenants && menuItem.minTenants > 1) {
      const tenant = useTenantStore()
      await tenant.ensureLoaded()
      // 用部署级租户数（与侧栏 usePermission 同口径），不因 USER 可见集窄而被误挡
      if (tenant.deploymentTenantCount < menuItem.minTenants) {
        return { name: 'my-quota' }
      }
    }
    return true
  }

  // 非菜单路由（旧台遗留 / 工具页 / 内置帮助文档）：沿用 meta.permissions 粒度判定
  const required = to.meta.permissions as string[] | undefined
  if (required && required.length > 0 && !required.every(code => userStore.hasPermission(code))) {
    // P0-B：同样跳 403 页，并把缺失的权限码全部带上（用户可能同时缺多个）
    const missing = required.filter(code => !userStore.hasPermission(code))
    return { path: '/403', query: { from: to.path, missing: missing.join(',') } }
  }

  // 【2026-11-10】非菜单路由也支持 roles 逻辑角色（内置帮助文档 /docs 用）。
  // 此前守卫只对「命中菜单项」的路由判 roles，工具页写 roles 会被静默忽略；
  // 这里补齐后，roles 成为菜单路由与非菜单路由统一的角色口径。
  const requiredRoles = to.meta.roles as LogicalRole[] | undefined
  if (requiredRoles && requiredRoles.length > 0 && !userStore.hasLogicalRoleOneOf(requiredRoles)) {
    return { path: '/403', query: { from: to.path, role: requiredRoles.join(',') } }
  }

  return true
})

/**
 * 浏览器标签标题：meta.title 是 i18n key，经全局 t() 解析。
 * 语言切换不改变路由，afterEach 不会触发，因此额外监听 i18n 的全局 locale，
 * 让用户点顶栏语言按钮后标签标题也立即跟着变。
 *
 * vue-i18n 的 Composer 泛型签名极深，直接访问 i18n.global.t / locale 会触发
 * TS2589（类型实例化过深）；这里通过 any 只取运行时需要的两个成员并显式标注类型。
 */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
const i18nGlobal = (i18n as any).global as {
  t: (key: string) => string
  locale: { value: string }
}

function syncDocumentTitle() {
  const key = router.currentRoute.value.meta.title as string | undefined
  const suffix = i18nGlobal.t('app.consoleTitle')
  document.title = key ? `${i18nGlobal.t(key)} · ${suffix}` : suffix
}

router.afterEach(syncDocumentTitle)
watch(() => i18nGlobal.locale.value, syncDocumentTitle)

export default router
