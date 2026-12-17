/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 * @author Trunkline Team
 */

/**
 * Copilot 侧栏的全局单例开关（方案 §3.3 四类入口共用一套交互后端）。
 *
 * <p>顶栏图标、配置页 [问AI]、画像页 [AI生成] 等都通过本 composable 打开同一个
 * 侧栏并传入上下文，避免每个页面自己挂一套抽屉。</p>
 */

import { ref } from 'vue'

export interface CopilotContext {
  /** 当前页面关联的配置键（问句自动加前缀）。 */
  key?: string
  /** 入口自带任务类型，省掉一次 LLM 意图分类。 */
  taskType?: string
}

const visible = ref(false)
const context = ref<CopilotContext>({})
/**
 * 总闸状态的模块级共享副本：由 ConsoleLayout 的状态同步层写入，页内入口只读。
 * 这样画像页/配置页不必各自再开一条 SSE + 轮询（方案要求四类入口同一套状态源）。
 */
const enabled = ref(false)

export function useCopilot() {
  const open = (ctx: CopilotContext = {}) => {
    context.value = ctx
    visible.value = true
  }
  const close = () => {
    visible.value = false
  }
  const setEnabled = (value: boolean) => {
    enabled.value = value
  }
  return { visible, context, enabled, open, close, setEnabled }
}
