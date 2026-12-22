/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 * @author Trunkline Team
 */

/**
 * AI 助手 API（方案 §3.3 / §3.3.5）。
 *
 * <p>两类通道：</p>
 * <ol>
 *   <li>普通 JSON 端点（axios，走 request 拦截器的 token/租户注入与 401 处理）；</li>
 *   <li>SSE 流式端点（POST + fetch，EventSource 只支持 GET 故不可用）——自行拼 token 头、
 *       按 SSE 帧边界解析 event/data，支持 AbortController 停止与前端 30s 超时。</li>
 * </ol>
 *
 * <p>总闸关闭时业务端点返回 404；元端点 status/events 豁免 404 但仍需管理员身份。</p>
 */

import request from '@/utils/request'
import type { RouterResponse } from '@/types'

/** 单个 assistant 配置键的回显（配置页 AI 助手分区）。 */
export interface AssistantConfigItem {
  fullKey: string
  value: string
  defaultValue: string
  /** 是否可在 UI 热改（第三方 key 只走环境变量，不可改）。 */
  editable?: boolean
}

/** 助手状态元端点返回体（总闸关闭时仍可拉取，用于入口对账）。 */
export interface AssistantStatus {
  enabled: boolean
  llmAvailable: boolean
}

/** 本月 AI 助手企业消耗（成本独立核算，助手系统 key 不进普通账单）。 */
export interface AssistantCost {
  totalTokens: number
  taskCount: number
  /** 估算金额（元）；无价表时为 null，展示「待定价」。 */
  estimatedCostCny: string | null
  priced: boolean
}

/** A1/A6 非流式回答：answer 文本 + 引用出处（供 chip 渲染）。 */
export interface AssistantAnswer {
  text: string
  guardrailHit: boolean
  citedKeys: string[]
  citedEntryIds: string[]
}

/** 画像草稿字段（与后端 ProfileUpsertRequest 对齐）。 */
export interface ProfileDraft {
  canonicalId: string
  modelId: string
  vendor?: string
  serviceType?: string
  aliases?: string[]
  strengths?: {
    code?: string
    chinese?: string
    math?: string
    reasoning?: string
  }
  useCases?: string[]
  functionCall?: string
  contextWindow?: string
  multimodal?: string
  streaming?: boolean
  cost?: string
  latency?: string
  description?: string
  version?: number
  reason?: string
}

/** 画像确认入库后的返回体（ProfileAdminView）。 */
export interface ProfileAdminView extends ProfileDraft {
  source: string
  enabled?: boolean
  updatedAt?: string
}

/** 未命中时的结构化可点候选项（后端 meta.suggestions）。 */
export interface StreamSuggestion {
  title: string
  menuPath: string
  /** 点击后以该问题重新提问（R12：优先 title，确保能命中同一单元）。 */
  question: string
}

/** 多轮上下文轮次（P1 §4.5）：只含问题文本与命中单元 ID，绝不含答案正文。 */
export interface ConversationTurn {
  question: string
  unitIds: string[]
}

/** 流末出处元数据（后端 meta 帧；新字段均可选，兼容旧客户端/旧服务端）。 */
export interface StreamMeta {
  citedKeys: string[]
  citedEntryIds: string[]
  guardrailHit: boolean
  /** 与 citedEntryIds 按下标一一对应，来自 index.yml 人工撰写字段。 */
  citedTitles?: string[]
  citedSummaries?: string[]
  citedMenuPaths?: string[]
  /** 未命中路径携带的可点候选；越界路径保持空。 */
  suggestions?: StreamSuggestion[]
  /** 本轮参与检索/越界的单元 ID，供下一轮带上多轮上下文（只传 ID，不传正文）。 */
  contextEntryIds?: string[]
}

/** 流式回调集合。 */
export interface StreamHandlers {
  /** 逐 chunk 文本（后端已做过 chunk 级引用 guardrail，前端直接追加渲染）。 */
  onChunk: (text: string) => void
  /** 流末出处元数据（仅一帧，用于渲染可点击 chip）。 */
  onMeta?: (meta: StreamMeta) => void
  /** 流正常结束（收到 done 帧）。 */
  onDone: () => void
  /** 失败/降级：timeout 为前端 30s 超时，rate-limit 为 429，其余按后端文案展示。 */
  onError: (message: string, kind: 'timeout' | 'rate-limit' | 'network' | 'server') => void
}

/** 流式控制句柄：调用 abort() 可中止订阅（[停止生成] 按钮）。 */
export interface StreamHandle {
  abort: () => void
  promise: Promise<void>
}

export const ASSISTANT_TASK_TYPES = {
  QA: 'config-qa',
  EXPLAIN: 'A6',
  GENERATE_PROFILE: 'generate-profile'
} as const

/** P2 使用分析（审计派生）。 */
export interface AssistantAnalytics {
  total: number
  success: number
  noHit: number
  guardrailBlocked: number
  /** 百分比（0..100，保留 2 位）。 */
  hitRate: number
  guardrailRate: number
  firstTokenP95Ms: number | null
  topNoHitQuestions: Array<{ label: string; count: number }>
  topPromptFingerprints: Array<{ label: string; count: number }>
  windowStart: string
  windowEnd: string
}

/** 拉取助手使用分析（默认最近 30 天，服务端夹到 1..90）。 */
export const getAssistantAnalytics = (days = 30) =>
  request.get<RouterResponse<AssistantAnalytics>>('/assistant/analytics', { params: { days } })

/** 拉取助手状态（加载/重连对账，豁免总闸 404）。 */
export const getAssistantStatus = () =>
  request.get<RouterResponse<AssistantStatus>>('/assistant/status')

/** 本月助手企业消耗（配置页「企业消耗」卡片）。 */
export const getAssistantCost = () =>
  request.get<RouterResponse<AssistantCost>>('/assistant/cost')

/** assistant 配置键当前值（总闸关闭时仍可拉取）。 */
export const getAssistantConfig = () =>
  request.get<RouterResponse<AssistantConfigItem[]>>('/assistant/config')

/**
 * 助手真正可调用的 chat 模型（配置页下拉数据源）。
 *
 * 与 /v1/models 同源（路由分组名），而非配置态实例名——后者 loopback 调
 * /v1/chat/completions 必 404 降级成一次性兜底文案，表现为「不是流式」。
 */
export const getAssistantModels = () =>
  request.get<RouterResponse<string[]>>('/assistant/available-models')

/** 热改单个 assistant 配置键（即时生效、无需重启；第三方 key 键服务端拒写）。 */
export const updateAssistantConfig = (key: string, value: string) =>
  request.put<RouterResponse<{ key: string; value: string }>>('/assistant/config', { key, value })

/**
 * P1 截图提问：识别图片文字（data URI），后端只返回识别文本、不写审计。
 * 非多模态模型返回空 text，调用方降级为「请手动输入报错文字」。
 */
export const recognizeAssistantImage = (dataUri: string) =>
  request.post<RouterResponse<{ text: string }>>('/assistant/recognize-image', { image: dataUri })

/** A1/A6 非流式问答（保留给不需要流式的场景，如键旁解释的短文本）。 */
export const askAssistant = (question: string, taskType?: string) =>
  request.post<RouterResponse<AssistantAnswer>>('/assistant/qa', { question, taskType })

/** T-A2 生成画像草稿（不落库，前端先回显确认）。 */
export const generateProfile = (modelName: string) =>
  request.post<RouterResponse<ProfileDraft>>('/assistant/generate-profile', { modelName })

/** T-A2 确认草稿入库（source=ai，复用 PUT 写链路；409 由调用方保留草稿处理）。 */
export const confirmProfile = (draft: ProfileDraft) =>
  request.post<RouterResponse<ProfileAdminView>>('/assistant/confirm-profile', draft)

/** API 基础路径：与 request.ts 的 baseURL 同源，兼容空值/末尾斜杠。 */
function apiBase(): string {
  return (import.meta.env.VITE_API_BASE_URL || '/api').replace(/\/+$/, '')
}

/**
 * 构造流式请求头（与 request.ts 拦截器同口径，但 fetch 不走拦截器）。
 */
function streamHeaders(): Record<string, string> {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' }
  const token = localStorage.getItem('admin_token')
  if (token) headers['Trunkline_Token'] = token
  const tenantId = localStorage.getItem('trunkline_tenant_id')
  if (tenantId) headers['X-Tenant-Id'] = tenantId
  return headers
}

/** 单个 SSE 帧（后端只发 event/data 两行；忽略注释心跳与未知字段）。 */
interface SseFrame {
  event: string
  data: string
}

/**
 * 从累积缓冲区切出完整 SSE 帧。
 *
 * <p>SSE 帧以空行分隔；HTTP chunk 边界可能在任意字节处，必须把残片留到下一帧再拼。
 * 逐行解析只认 `event:` 与 `data:` 前缀，`data` 多帧按 SSE 规范用 '\n' 拼接。</p>
 *
 * @param buffer 累积文本（函数原地消费已完成的帧，返回剩余残片）
 */
export function parseSseFrames(buffer: string): { frames: SseFrame[]; rest: string } {
  const frames: SseFrame[] = []
  const blocks = buffer.split(/\r?\n\r?\n/)
  const rest = blocks.pop() ?? ''
  for (const block of blocks) {
    let event = 'message'
    const dataLines: string[] = []
    for (const line of block.split(/\r?\n/)) {
      if (line.startsWith('event:')) {
        event = line.slice(6).trim()
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).replace(/^ /, ''))
      }
      // ':' 开头是注释行（保活心跳），忽略
    }
    if (dataLines.length > 0 || event !== 'message') {
      frames.push({ event, data: dataLines.join('\n') })
    }
  }
  return { frames, rest }
}

/**
 * A1/A6 流式问答（POST + fetch + ReadableStream）。
 *
 * <p>降级文案由调用方决定（不在此处弹 toast）：四类失败通过 onError 的 kind 区分。
 * 30s 前端超时与后端 timeout-seconds 双保险；abort() 后不再触发任何回调。</p>
 */
export function streamAssistant(
  question: string,
  taskType: string | undefined,
  handlers: StreamHandlers,
  context: ConversationTurn[] = [],
  language = 'zh',
  timeoutMs = 60_000
): StreamHandle {
  const controller = new AbortController()
  let settled = false
  let timer: ReturnType<typeof setTimeout> | null = null

  const finish = () => {
    if (timer !== null) clearTimeout(timer)
    settled = true
  }

  const promise = (async () => {
    timer = setTimeout(() => {
      if (!settled) {
        controller.abort()
        handlers.onError('AI 响应超时，请稍后重试', 'timeout')
        finish()
      }
    }, timeoutMs)

    try {
      const response = await fetch(`${apiBase()}/assistant/stream`, {
        method: 'POST',
        headers: streamHeaders(),
        body: JSON.stringify({ question, taskType, context, language }),
        signal: controller.signal
      })

      if (response.status === 404) {
        handlers.onError('AI 助手已关闭', 'server')
        finish()
        return
      }
      if (response.status === 429) {
        handlers.onError('操作过于频繁，请稍后重试', 'rate-limit')
        finish()
        return
      }
      if (!response.ok || !response.body) {
        handlers.onError(`AI 服务暂时不可用（${response.status}）`, 'server')
        finish()
        return
      }

      const reader = response.body.getReader()
      const decoder = new TextDecoder()
      let buffer = ''

      const consume = (frame: SseFrame): boolean => {
        if (settled) return false
        if (frame.event === 'chunk') {
          handlers.onChunk(frame.data)
        } else if (frame.event === 'meta') {
          try {
            const meta = JSON.parse(frame.data) as Partial<StreamMeta>
            const parsed: StreamMeta = {
              citedKeys: Array.isArray(meta.citedKeys) ? meta.citedKeys : [],
              citedEntryIds: Array.isArray(meta.citedEntryIds) ? meta.citedEntryIds : [],
              guardrailHit: meta.guardrailHit === true
            }
            const strArray = (v: unknown): string[] | undefined =>
              Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string') : undefined
            const titles = strArray(meta.citedTitles)
            const summaries = strArray(meta.citedSummaries)
            const menuPaths = strArray(meta.citedMenuPaths)
            if (titles) parsed.citedTitles = titles
            if (summaries) parsed.citedSummaries = summaries
            if (menuPaths) parsed.citedMenuPaths = menuPaths
            if (Array.isArray(meta.suggestions)) {
              parsed.suggestions = meta.suggestions.flatMap(s => {
                if (!s || typeof s !== 'object') return []
                const o = s as unknown as Record<string, unknown>
                if (typeof o.title !== 'string' || typeof o.question !== 'string') return []
                return [{
                  title: o.title,
                  menuPath: typeof o.menuPath === 'string' ? o.menuPath : '',
                  question: o.question
                }]
              })
            }
            const contextIds = strArray(meta.contextEntryIds)
            if (contextIds) parsed.contextEntryIds = contextIds
            handlers.onMeta?.(parsed)
          } catch {
            // 出处解析失败不影响已流式输出的正文（降级为无 chip）
          }
        } else if (frame.event === 'done') {
          handlers.onDone()
          finish()
          return false
        } else if (frame.event === 'error') {
          handlers.onError(frame.data || 'AI 服务暂时不可用', 'server')
          finish()
          return false
        }
        return true
      }

      for (;;) {
        const { done, value } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        const { frames, rest } = parseSseFrames(buffer)
        buffer = rest
        for (const frame of frames) {
          if (!consume(frame)) return
        }
      }
      // 流结束但未收到 done：按异常处理（不静默当作成功）
      if (!settled) {
        handlers.onError('AI 响应中断，请重试', 'network')
        finish()
      }
    } catch (error) {
      if (!settled) {
        const aborted = controller.signal.aborted
        if (!aborted) {
          handlers.onError(
            error instanceof Error ? error.message : 'AI 服务暂时不可用',
            'network'
          )
        }
        finish()
      }
    }
  })()

  return {
    abort: () => {
      if (!settled) controller.abort()
      finish()
    },
    promise
  }
}
