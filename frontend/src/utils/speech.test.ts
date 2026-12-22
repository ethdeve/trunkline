// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createSpeechRecognition } from './speech'

describe('speech 语音输入能力探测', () => {
  afterEach(() => {
    delete (window as unknown as { SpeechRecognition?: unknown }).SpeechRecognition
    delete (window as unknown as { webkitSpeechRecognition?: unknown }).webkitSpeechRecognition
  })

  it('不支持时返回 null（UI 据此隐藏麦克风）', () => {
    expect(createSpeechRecognition()).toBeNull()
  })

  it('webkit 前缀兼容并初始化参数', () => {
    const start = vi.fn()
    const scope = window as unknown as {
      webkitSpeechRecognition?: new () => {
        lang: string; continuous: boolean; interimResults: boolean; start: () => void
      }
    }
    scope.webkitSpeechRecognition = class {
      lang = ''
      continuous = true
      interimResults = true
      start = start
    }
    const r = createSpeechRecognition()!
    expect(r).not.toBeNull()
    r.lang = 'zh-CN'
    r.continuous = false
    r.interimResults = false
    r.start()
    expect(start).toHaveBeenCalled()
    expect(r.lang).toBe('zh-CN')
  })
})
