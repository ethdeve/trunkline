<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->

<script setup lang="ts">
/**
 * AI 助手悬浮气泡入口（类豆包悬浮球）。
 *
 * <p>总闸启用时由 ConsoleLayout 以 v-if 渲染；固定定位悬浮在页面右侧，
 * 支持拖动换位（位置持久化到 localStorage），拖动与点击通过位移阈值区分：
 * 未超过阈值视为点击 → 打开 Copilot 侧栏。用 Pointer 事件同时兼容鼠标与触屏。</p>
 */

import { onMounted, onUnmounted, reactive } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElIcon } from 'element-plus'
import { ChatDotRound } from '@element-plus/icons-vue'
import { useCopilot } from '@/composables/useCopilot'

const { t } = useI18n()
const { open } = useCopilot()

const POS_KEY = 'trunkline.assistant.bubble.pos'
/** 拖动判定阈值（px）：位移小于该值视为点击。 */
const DRAG_THRESHOLD = 5
const SIZE = 48

const pos = reactive({ x: 0, y: 0 })

const clamp = (x: number, y: number) => ({
  x: Math.min(Math.max(x, 4), window.innerWidth - SIZE - 4),
  y: Math.min(Math.max(y, 4), window.innerHeight - SIZE - 4)
})

const loadPos = () => {
  try {
    const raw = localStorage.getItem(POS_KEY)
    if (raw) {
      const saved = JSON.parse(raw) as { x: number; y: number }
      Object.assign(pos, clamp(saved.x, saved.y))
      return
    }
  } catch {
    /* 脏数据按默认位置处理 */
  }
  Object.assign(pos, clamp(window.innerWidth - SIZE - 24, window.innerHeight - SIZE - 96))
}

let dragging = false
let pressed = false
let startX = 0
let startY = 0
let originX = 0
let originY = 0

const onPointerDown = (e: PointerEvent) => {
  pressed = true
  dragging = false
  startX = e.clientX
  startY = e.clientY
  originX = pos.x
  originY = pos.y
  // jsdom 无 pointerId / 实现会抛错，特性探测 + 容错兜底
  try {
    (e.currentTarget as HTMLElement).setPointerCapture?.(e.pointerId)
  } catch {
    /* 捕获失败不影响拖动（鼠标场景事件仍会派发到元素上） */
  }
}

const onPointerMove = (e: PointerEvent) => {
  if (!pressed) return
  const dx = e.clientX - startX
  const dy = e.clientY - startY
  if (!dragging && Math.hypot(dx, dy) > DRAG_THRESHOLD) {
    dragging = true
  }
  if (dragging) {
    Object.assign(pos, clamp(originX + dx, originY + dy))
  }
}

const onPointerUp = () => {
  if (pressed && !dragging) {
    open({ taskType: 'config-qa' })
  }
  pressed = false
  dragging = false
}

const persistPos = () => {
  try {
    localStorage.setItem(POS_KEY, JSON.stringify({ x: pos.x, y: pos.y }))
  } catch {
    /* 存储不可用时静默降级（仅位置记忆丢失） */
  }
}

const onPointerEnd = () => {
  const moved = dragging
  onPointerUp()
  if (moved) persistPos()
}

const onResize = () => Object.assign(pos, clamp(pos.x, pos.y))

onMounted(() => {
  loadPos()
  window.addEventListener('resize', onResize)
})

onUnmounted(() => window.removeEventListener('resize', onResize))
</script>

<template>
  <button
    type="button"
    class="ai-fab"
    :title="t('assistant.open')"
    :aria-label="t('assistant.open')"
    :style="{ left: pos.x + 'px', top: pos.y + 'px' }"
    @pointerdown="onPointerDown"
    @pointermove="onPointerMove"
    @pointerup="onPointerEnd"
    @pointercancel="onPointerEnd"
    @keydown.enter.prevent="open({ taskType: 'config-qa' })"
    @keydown.space.prevent="open({ taskType: 'config-qa' })"
  >
    <el-icon :size="24"><ChatDotRound /></el-icon>
    <span class="ai-fab__pulse" />
  </button>
</template>

<style scoped>
.ai-fab {
  position: fixed;
  z-index: 2000;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 48px;
  height: 48px;
  border: none;
  border-radius: 50%;
  color: #fff;
  cursor: grab;
  background: linear-gradient(135deg, var(--el-color-primary) 0%, var(--el-color-primary-light-3) 100%);
  box-shadow: 0 4px 14px rgba(0, 0, 0, 0.24);
  transition: transform 0.15s ease, box-shadow 0.15s ease;
  touch-action: none;
  user-select: none;
}

.ai-fab:hover {
  transform: scale(1.08);
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.3);
}

.ai-fab:active {
  cursor: grabbing;
  transform: scale(0.96);
}

/* 无障碍：键盘焦点可见 + 高对比度模式边界 */
.ai-fab:focus-visible {
  outline: 3px solid var(--el-color-primary);
  outline-offset: 3px;
}

@media (prefers-contrast: more) {
  .ai-fab {
    border: 2px solid var(--el-text-color-primary);
    box-shadow: none;
  }
}

/* 呼吸光圈：提示这是可交互的 AI 入口 */
.ai-fab__pulse {
  position: absolute;
  inset: -4px;
  border-radius: 50%;
  border: 2px solid var(--el-color-primary-light-5);
  animation: ai-fab-pulse 2.4s ease-out infinite;
  pointer-events: none;
}

@keyframes ai-fab-pulse {
  0% { opacity: 0.8; transform: scale(0.92); }
  70% { opacity: 0; transform: scale(1.25); }
  100% { opacity: 0; transform: scale(1.25); }
}
</style>
