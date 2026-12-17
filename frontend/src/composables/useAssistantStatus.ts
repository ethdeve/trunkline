/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 * @author Trunkline Team
 */

/**
 * AI 助手状态同步（方案 §3.2 ④ / §3.3.5）。
 *
 * <p>三条保险并存，任何一条单独失效都不会让入口图标停在错误态：</p>
 * <ol>
 *   <li><b>快路径</b>：SSE `GET /assistant/events` 的 heartbeat 帧携带 enabled（服务端 5s 一帧，
 *       总闸翻转由跨副本广播驱动）；</li>
 *   <li><b>对账</b>：SSE 断线重连后立即拉 status 终值；</li>
 *   <li><b>慢兜底</b>：每 8s 轻量拉一次 status（广播 best-effort 可能丢失且 SSE 未断线，
 *       此路保证 ≤10s 自愈到真实状态）。</li>
 * </ol>
 *
 * <p>status/events 都是元端点：总闸关闭时仍可用，但仍走管理员鉴权——所以只在
 * ops/admin 页面启动本 composable，避免其他人拿到 401/403 噪声。</p>
 */

import { onBeforeUnmount, ref } from 'vue'
import { getAssistantStatus, parseSseFrames, type AssistantStatus } from '@/api/assistant'

/** 与后端 events 的心跳间隔（5s）对齐；断线后 5s 重连。 */
const RECONNECT_MS = 5_000
/** 广播丢失兜底轮询间隔（方案要求 ≤10s）。 */
const POLL_MS = 8_000

export function useAssistantStatus() {
  /** 总闸状态；false 时 Copilot 入口不渲染（后端业务端点同时 404 双保险）。 */
  const enabled = ref(false)
  /** 后端 LLM 可用性（仅提示用，不作为入口显隐条件）。 */
  const llmAvailable = ref(false)
  /** 至少成功拉过一次 status（未就绪前不渲染入口，避免一闪而过）。 */
  const ready = ref(false)

  let polling: ReturnType<typeof setInterval> | null = null
  let reconnect: ReturnType<typeof setTimeout> | null = null
  let eventsAbort: AbortController | null = null
  let stopped = false

  const applyStatus = (data: AssistantStatus) => {
    enabled.value = data.enabled === true
    llmAvailable.value = data.llmAvailable === true
    ready.value = true
  }

  /** 拉取 status 终值（重连、轮询、初始化共用；失败不改变上次已知状态）。 */
  const loadStatus = async (): Promise<void> => {
    try {
      const res = await getAssistantStatus()
      if (res.data?.success && res.data.data) applyStatus(res.data.data)
    } catch {
      /* 元端点异常不打断入口渲染：保留上次已知状态，下轮轮询再对账 */
    }
  }

  function clearReconnect() {
    if (reconnect !== null) {
      clearTimeout(reconnect)
      reconnect = null
    }
  }

  function scheduleReconnect() {
    clearReconnect()
    if (stopped) return
    reconnect = setTimeout(() => {
      reconnect = null
      if (!stopped) void connectEvents()
    }, RECONNECT_MS)
  }

  /** 连接状态翻转 SSE；心跳帧 data 即 enabled 字符串（'true'/'false'）。 */
  async function connectEvents(): Promise<void> {
    if (stopped) return
    eventsAbort?.abort()
    const controller = new AbortController()
    eventsAbort = controller

    try {
      const rawBase = (import.meta.env.VITE_API_BASE_URL || '/api').replace(/\/+$/, '')
      const headers: Record<string, string> = {}
      const token = localStorage.getItem('admin_token')
      if (token) headers['Trunkline_Token'] = token
      const tenantId = localStorage.getItem('trunkline_tenant_id')
      if (tenantId) headers['X-Tenant-Id'] = tenantId

      const response = await fetch(`${rawBase}/assistant/events`, {
        headers,
        signal: controller.signal
      })
      if (stopped || controller.signal.aborted) return
      if (!response.ok || !response.body) {
        scheduleReconnect()
        return
      }

      const reader = response.body.getReader()
      const decoder = new TextDecoder()
      let buffer = ''
      for (;;) {
        const { done, value } = await reader.read()
        if (done || stopped || controller.signal.aborted) break
        buffer += decoder.decode(value, { stream: true })
        const { frames, rest } = parseSseFrames(buffer)
        buffer = rest
        for (const frame of frames) {
          if (frame.event === 'heartbeat' || frame.event === 'message') {
            if (frame.data === 'true' || frame.data === 'false') {
              enabled.value = frame.data === 'true'
            }
          }
        }
      }
      // SSE 断开：立即用 status 终值对账，再安排重连
      if (!stopped) {
        await loadStatus()
        scheduleReconnect()
      }
    } catch {
      if (!stopped) {
        await loadStatus()
        scheduleReconnect()
      }
    }
  }

  /** 启动：先拉一次 status，再开 SSE 快路径 + 轮询慢兜底（幂等）。 */
  const start = () => {
    if (stopped || polling !== null) return
    stopped = false
    void loadStatus().then(() => {
      if (!stopped) void connectEvents()
    })
    polling = setInterval(() => {
      if (!stopped) void loadStatus()
    }, POLL_MS)
  }

  /** 停止并清理所有连接/定时器（路由卸载、权限变化时调用，幂等）。 */
  const stop = () => {
    stopped = true
    clearReconnect()
    if (polling !== null) {
      clearInterval(polling)
      polling = null
    }
    eventsAbort?.abort()
    eventsAbort = null
  }

  onBeforeUnmount(stop)

  return { enabled, llmAvailable, ready, loadStatus, start, stop }
}
