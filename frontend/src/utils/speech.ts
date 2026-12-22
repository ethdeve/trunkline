/*
 * Copyright (c) 2026 Trunkline Team. All Rights Reserved.
 * @author Trunkline Team
 */

/**
 * P2 语音输入：浏览器 SpeechRecognition 的最小封装。
 *
 * <p>只做「语音 → 文字」，与截图识别同口径：结果回填输入框由用户确认后再发送，
 * 不自动进问答链路/审计。不支持的浏览器（Safari 旧版 / 部分内核）返回 null，
 * UI 隐藏麦克风入口，不弹死按钮。</p>
 */

export interface SpeechRecognitionLike {
  lang: string
  continuous: boolean
  interimResults: boolean
  start: () => void
  stop: () => void
  onresult: ((event: {
    resultIndex: number
    results: ArrayLike<ArrayLike<{ transcript: string }> & { isFinal: boolean }>
  }) => void) | null
  onerror: ((event: { error: string }) => void) | null
  onend: (() => void) | null
}

/** 取浏览器原生识别器构造器（含 webkit 前缀兼容），不支持返回 null。 */
export function createSpeechRecognition(): SpeechRecognitionLike | null {
  const scope = window as unknown as {
    SpeechRecognition?: new () => SpeechRecognitionLike
    webkitSpeechRecognition?: new () => SpeechRecognitionLike
  }
  const Ctor = scope.SpeechRecognition || scope.webkitSpeechRecognition
  return Ctor ? new Ctor() : null
}
