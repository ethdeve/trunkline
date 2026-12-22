// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { parseSseFrames, streamAssistant, type StreamMeta } from './assistant'

/**
 * AI 助手流式链路回归（方案 §9 验收 1 / 9）。
 *
 * <p>重点守住两条容易回归的纪律：① HTTP chunk 边界可在任意字节处断开，SSE 帧必须
 * 拼齐再解析；② 出处 meta 帧单独解析，正文逐字输出不受影响、失败不弹 toast。</p>
 */

function makeSseResponse(chunks: string[], status = 200): Response {
  let index = 0
  const encoder = new TextEncoder()
  return {
    ok: status >= 200 && status < 300,
    status,
    body: {
      getReader: () => ({
        read: async () => {
          if (index >= chunks.length) return { done: true, value: undefined }
          const value = encoder.encode(chunks[index++])
          return { done: false, value }
        }
      })
    }
  } as unknown as Response
}

describe('parseSseFrames（跨 chunk 帧边界）', () => {
  it('切出 chunk/meta 帧并把残片留给下一轮', () => {
    const first = parseSseFrames('event: chunk\ndata: 你好\n\nevent: meta\nda')
    expect(first.frames).toEqual([{ event: 'chunk', data: '你好' }])
    expect(first.rest).toBe('event: meta\nda')

    const second = parseSseFrames(`${first.rest}ta: {"ok":true}\n\n`)
    expect(second.frames).toEqual([{ event: 'meta', data: '{"ok":true}' }])
    expect(second.rest).toBe('')
  })

  it('忽略注释心跳行，data 多个字段按规范用换行拼接', () => {
    const { frames } = parseSseFrames(': ping\nevent: meta\ndata: {"a":1}\ndata: {"b":2}\n\n')
    expect(frames).toEqual([{ event: 'meta', data: '{"a":1}\n{"b":2}' }])
  })

  it('只有 data 的帧按 message 事件解析', () => {
    expect(parseSseFrames('data: hello\n\n').frames).toEqual([{ event: 'message', data: 'hello' }])
  })
})

describe('streamAssistant（流式体验与降级）', () => {
  beforeEach(() => {
    localStorage.clear()
    vi.stubGlobal('fetch', vi.fn())
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('逐字回调 + 流末出处 meta + done，保持事件顺序', async () => {
    const meta: StreamMeta = {
      citedKeys: ['trunkline.savings.routing.enabled'],
      citedEntryIds: ['FU-providers'],
      guardrailHit: false
    }
    vi.mocked(fetch).mockResolvedValueOnce(makeSseResponse([
      'event: chunk\ndata: 先给人话结论\n\n',
      'event: chunk\ndata: ，再展开细节\n\n',
      `event: meta\ndata: ${JSON.stringify(meta)}\n\n`,
      'event: done\ndata: [DONE]\n\n'
    ]))

    const events: string[] = []
    let gotMeta: StreamMeta | undefined
    const handle = streamAssistant('问题', 'config-qa', {
      onChunk: text => events.push(text),
      onMeta: m => { gotMeta = m },
      onDone: () => events.push('[DONE]'),
      onError: () => events.push('[ERROR]')
    })
    await handle.promise

    expect(events).toEqual(['先给人话结论', '，再展开细节', '[DONE]'])
    expect(gotMeta).toEqual(meta)
    // POST 而非 EventSource（GET）：fetch 调用带自定义头与 token
    const [url, init] = vi.mocked(fetch).mock.calls[0]
    expect(String(url)).toContain('/assistant/stream')
    expect(init?.method).toBe('POST')
  })

  it('429 走 rate-limit 降级，不发成功回调', async () => {
    vi.mocked(fetch).mockResolvedValueOnce(makeSseResponse([], 429))
    const errors: string[] = []
    const handle = streamAssistant('问题', undefined, {
      onChunk: () => errors.push('chunk'),
      onDone: () => errors.push('done'),
      onError: (_msg, kind) => errors.push(kind)
    })
    await handle.promise

    expect(errors).toEqual(['rate-limit'])
  })

  it('abort 后不再触发任何回调（[停止生成] 语义）', async () => {
    vi.mocked(fetch).mockResolvedValueOnce(makeSseResponse([
      'event: chunk\ndata: 第一段\n\n',
      'event: chunk\ndata: 第二段\n\n',
      'event: done\ndata: [DONE]\n\n'
    ]))
    const chunks: string[] = []
    const handle = streamAssistant('问题', undefined, {
      onChunk: t => chunks.push(t),
      onDone: () => chunks.push('done'),
      onError: () => chunks.push('error')
    })
    handle.abort()
    await handle.promise

    expect(chunks).toEqual([])
  })

  it('meta 白名单解析扩展出处三元组与未命中候选（R18）', async () => {
    const meta = {
      citedKeys: [],
      citedEntryIds: ['FU-providers'],
      guardrailHit: false,
      citedTitles: ['接入管理'],
      citedSummaries: ['添加厂商、配置模型价格与额度'],
      citedMenuPaths: ['团队 → 接入管理'],
      suggestions: [{ title: '平台总览', menuPath: '平台 → 平台总览', question: '平台总览' }]
    }
    vi.mocked(fetch).mockResolvedValueOnce(makeSseResponse([
      `event: meta\ndata: ${JSON.stringify(meta)}\n\n`,
      'event: done\ndata: [DONE]\n\n'
    ]))
    let gotMeta: StreamMeta | undefined
    const handle = streamAssistant('问题', undefined, {
      onChunk: () => {},
      onMeta: m => { gotMeta = m },
      onDone: () => {},
      onError: () => {}
    })
    await handle.promise

    expect(gotMeta).toEqual(meta)
  })

  it('多轮上下文：context 随请求体发送，meta 解析回传 contextEntryIds', async () => {
    const meta = {
      citedKeys: [], citedEntryIds: [], guardrailHit: false,
      contextEntryIds: ['FU-a']
    }
    vi.mocked(fetch).mockResolvedValueOnce(makeSseResponse([
      `event: meta\ndata: ${JSON.stringify(meta)}\n\n`,
      'event: done\ndata: [DONE]\n\n'
    ]))
    let gotMeta: StreamMeta | undefined
    await streamAssistant('那企业版呢？', 'config-qa', {
      onChunk: () => {},
      onMeta: m => { gotMeta = m },
      onDone: () => {},
      onError: () => {}
    }, [{ question: '多租户怎么建', unitIds: ['FU-a'] }]).promise

    expect(vi.mocked(fetch).mock.calls[0][1]?.body).toBe(
      JSON.stringify({
        question: '那企业版呢？', taskType: 'config-qa',
        context: [{ question: '多租户怎么建', unitIds: ['FU-a'] }], language: 'zh'
      })
    )
    expect(gotMeta?.contextEntryIds).toEqual(['FU-a'])
  })
})
