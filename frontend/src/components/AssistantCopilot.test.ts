// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick } from 'vue'
import { mount } from '@vue/test-utils'
import AssistantCopilot from './AssistantCopilot.vue'
import type { StreamHandlers, StreamMeta } from '@/api/assistant'

/**
 * Copilot 逐字渲染回归：守住「onChunk 追加必须即时反映到 DOM」这条纪律。
 *
 * <p>历史 bug：answer 是普通对象，push 进 ref 数组后局部变量仍指向原始对象，
 * `answer.text += text` 绕过 proxy 不触发响应式更新，导致流式期间界面无变化，
 * 直到流末 streaming.value=false 才一次性显示完整文本（看起来「不是打字输出」）。
 * 修复：answer 用 reactive() 包装，逐 chunk 追加即刻重渲染。</p>
 */

const captured: { handlers: StreamHandlers | null } = { handlers: null }

const { streamAssistantMock } = vi.hoisted(() => ({ streamAssistantMock: vi.fn() }))
const { recognizeMock } = vi.hoisted(() => ({ recognizeMock: vi.fn() }))

vi.mock('@/api/assistant', () => ({
  streamAssistant: streamAssistantMock,
  recognizeAssistantImage: recognizeMock
}))

vi.mock('vue-i18n', () => ({
  useI18n: () => ({ t: (key: string) => key, locale: { value: 'zh-CN' } })
}))

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() })
}))

vi.mock('@element-plus/icons-vue', () => ({
  Promotion: { template: '<span />' },
  ChatDotRound: { template: '<span />' },
  CopyDocument: { template: '<span />' },
  Refresh: { template: '<span />' },
  Picture: { template: '<span />' },
  Microphone: { template: '<span />' }
}))

const DivStub = defineComponent({ template: '<div><slot name="header" /><slot /></div>' })
const ButtonStub = defineComponent({ template: '<button><slot /></button>' })
const SpanStub = defineComponent({ template: '<span><slot /></span>' })
const InputStub = defineComponent({
  props: { modelValue: { type: String, default: '' } },
  emits: ['update:modelValue'],
  template: '<textarea :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />'
})

function mountCopilot() {
  return mount(AssistantCopilot, {
    props: { modelValue: true },
    attachTo: document.body,
    global: {
      stubs: {
        ElDrawer: DivStub,
        ElButton: ButtonStub,
        ElIcon: SpanStub,
        ElTag: SpanStub,
        ElTooltip: DivStub,
        ElPopover: DivStub,
        ElInput: InputStub
      }
    }
  })
}

describe('AssistantCopilot 逐字渲染', () => {
  beforeEach(() => {
    captured.handlers = null
    streamAssistantMock.mockReset()
    recognizeMock.mockReset()
    streamAssistantMock.mockImplementation(
      (_question: string, _taskType: string | undefined, handlers: StreamHandlers) => {
        captured.handlers = handlers
        return { abort: vi.fn(), promise: Promise.resolve() }
      }
    )
    document.body.innerHTML = ''
    localStorage.clear()
  })

  it('每个 chunk 立即反映到 DOM，不等 onDone 才一次性显示', async () => {
    const wrapper = mountCopilot()
    await nextTick()

    // 点欢迎语里的第一个建议 chip 触发 send(s)，无需填输入框
    const chips = wrapper.findAll('button')
    expect(chips.length).toBeGreaterThan(0)
    await chips[0].trigger('click')
    await nextTick()
    expect(captured.handlers).not.toBeNull()

    const h = captured.handlers!
    h.onChunk('你')
    await nextTick()
    expect(wrapper.text()).toContain('你')

    h.onChunk('好')
    await nextTick()
    expect(wrapper.text()).toContain('你好')

    h.onChunk('世界')
    await nextTick()
    expect(wrapper.text()).toContain('你好世界')

    // 流末元数据与 done 不影响正文
    h.onMeta?.({ citedKeys: [], citedEntryIds: [], guardrailHit: false })
    h.onDone()
    await nextTick()
    expect(wrapper.text()).toContain('你好世界')

    wrapper.unmount()
  })

  it('连续多轮问答后全部消息保留，可上翻看到最早的问题', async () => {
    const wrapper = mountCopilot()
    await nextTick()

    // 连续发 3 轮（6 条消息），每轮点输入框 + 发送按钮触发 send()
    for (let i = 1; i <= 3; i++) {
      const textarea = wrapper.find('textarea')
      await textarea.setValue(`第 ${i} 个问题`)
      const buttons = wrapper.findAll('button')
      const sendBtn = buttons[buttons.length - 1]
      await sendBtn.trigger('click')
      await nextTick()
      const h = captured.handlers!
      h.onChunk(`第 ${i} 个回答`)
      h.onMeta?.({ citedKeys: [], citedEntryIds: [], guardrailHit: false })
      h.onDone()
      await nextTick()
    }

    // 旧实现 trimHistory 只留最近 4 条 → 第 1 轮的问题被丢弃；现在须全部可见
    expect(wrapper.text()).toContain('第 1 个问题')
    expect(wrapper.text()).toContain('第 1 个回答')
    expect(wrapper.text()).toContain('第 2 个问题')
    expect(wrapper.text()).toContain('第 3 个问题')
    expect(wrapper.text()).toContain('第 3 个回答')

    wrapper.unmount()
  })

  it('context 带预置问句时抽屉打开自动提问；重开抽屉不重发同一句', async () => {
    const ctx = { key: 'savings.threshold-percent', taskType: 'A6', question: '改了会怎样？' }
    const wrapper = mount(AssistantCopilot, {
      props: { modelValue: true, context: ctx },
      attachTo: document.body,
      global: { stubs: { ElDrawer: DivStub, ElButton: ButtonStub, ElIcon: SpanStub, ElTag: SpanStub, ElTooltip: DivStub, ElPopover: DivStub, ElInput: InputStub } }
    })
    await nextTick()

    // 打开即自动提问：问句走 send()，且带上配置键前缀
    expect(captured.handlers).not.toBeNull()
    expect(streamAssistantMock).toHaveBeenCalledWith(
      '关于配置键 savings.threshold-percent：改了会怎样？',
      'A6',
      expect.anything(),
      [],
      'zh'
    )
    captured.handlers!.onDone()
    await nextTick()

    // 模拟顶栏图标重开（modelValue false→true，context 引用不变）：不重发
    await wrapper.setProps({ modelValue: false })
    await nextTick()
    const callsAfterClose = streamAssistantMock.mock.calls.length
    await wrapper.setProps({ modelValue: true })
    await nextTick()
    expect(streamAssistantMock.mock.calls.length).toBe(callsAfterClose)

    // 再次点击入口（新 context 对象）：再问一次
    await wrapper.setProps({ context: { ...ctx } })
    await nextTick()
    expect(streamAssistantMock.mock.calls.length).toBe(callsAfterClose + 1)

    wrapper.unmount()
  })

  it('流结束但零正文：不再永动卡在 thinking，显示空回答兜底文案', async () => {
    const wrapper = mountCopilot()
    await nextTick()

    const textarea = wrapper.find('textarea')
    await textarea.setValue('零正文问题')
    const buttons = wrapper.findAll('button')
    await buttons[buttons.length - 1].trigger('click')
    await nextTick()

    const h = captured.handlers!
    // 后端 2026-12-19 修复前：只有 meta 帧无 chunk，done 后空文本消息永远显示 thinking
    h.onMeta?.({ citedKeys: ['k'], citedEntryIds: ['FU-x'], guardrailHit: false })
    await nextTick()
    expect(wrapper.text()).toContain('assistant.sidebar.thinking')

    h.onDone()
    await nextTick()
    expect(wrapper.text()).toContain('assistant.sidebar.emptyAnswer')
    expect(wrapper.text()).not.toContain('assistant.sidebar.thinking')

    wrapper.unmount()
  })

  it('出处 chip 显示人工标题/摘要/菜单路径，一键复制原始 Markdown', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText },
      configurable: true
    })
    const wrapper = mountCopilot()
    await nextTick()

    const textarea = wrapper.find('textarea')
    await textarea.setValue('节降键怎么调')
    const buttons = wrapper.findAll('button')
    await buttons[buttons.length - 1].trigger('click')
    await nextTick()

    const h = captured.handlers!
    h.onChunk('**结论**：先给人话结论')
    h.onMeta?.({
      citedKeys: [],
      citedEntryIds: ['FU-savings-keys'],
      guardrailHit: false,
      citedTitles: ['节降成本配置键'],
      citedSummaries: ['解释节降成本各配置键的含义与影响'],
      citedMenuPaths: ['全局配置 → 节降成本']
    })
    h.onDone()
    await nextTick()

    expect(wrapper.text()).toContain('节降成本配置键')
    expect(wrapper.text()).not.toContain('FU-savings-keys')
    expect(wrapper.text()).toContain('解释节降成本各配置键的含义与影响')
    expect(wrapper.text()).toContain('全局配置 → 节降成本')

    const copyBtn = wrapper.findAll('button').find(b => b.text().includes('assistant.sidebar.copy'))!
    await copyBtn.trigger('click')
    await nextTick()
    expect(writeText).toHaveBeenCalledWith('**结论**：先给人话结论')
    expect(wrapper.text()).toContain('assistant.sidebar.copied')

    wrapper.unmount()
  })

  it('一键复制与重新生成：重新生成复用同一 answerId、不新增消息', async () => {
    const wrapper = mountCopilot()
    await nextTick()

    const textarea = wrapper.find('textarea')
    await textarea.setValue('原问题')
    const buttons = wrapper.findAll('button')
    await buttons[buttons.length - 1].trigger('click')
    await nextTick()
    captured.handlers!.onChunk('第一版回答')
    captured.handlers!.onDone()
    await nextTick()

    const messagesBefore = wrapper.findAll('.copilot-msg').length
    const regenBtn = wrapper.findAll('button').find(b => b.text().includes('assistant.sidebar.regenerate'))!
    await regenBtn.trigger('click')
    await nextTick()

    expect(streamAssistantMock.mock.calls.length).toBe(2)
    expect(streamAssistantMock.mock.calls[1][0]).toBe('原问题')
    expect(wrapper.findAll('.copilot-msg').length).toBe(messagesBefore)
    captured.handlers!.onChunk('第二版回答')
    captured.handlers!.onDone()
    await nextTick()
    expect(wrapper.text()).toContain('第二版回答')
    expect(wrapper.text()).not.toContain('第一版回答')

    wrapper.unmount()
  })

  it('未命中候选渲染为可点卡片，点击以 title 重问', async () => {
    const wrapper = mountCopilot()
    await nextTick()

    const textarea = wrapper.find('textarea')
    await textarea.setValue('不存在的口语问题')
    const buttons = wrapper.findAll('button')
    await buttons[buttons.length - 1].trigger('click')
    await nextTick()
    captured.handlers!.onChunk('知识库未覆盖该问题。')
    captured.handlers!.onMeta?.({
      citedKeys: [],
      citedEntryIds: [],
      guardrailHit: false,
      suggestions: [{ title: '租户管理', menuPath: '系统 → 租户管理', question: '租户管理' }]
    })
    captured.handlers!.onDone()
    await nextTick()

    expect(wrapper.text()).toContain('assistant.sidebar.candidateTitle')
    const candidateBtn = wrapper.findAll('button').find(b => b.text().trim() === '租户管理')!
    await candidateBtn.trigger('click')
    await nextTick()

    expect(streamAssistantMock.mock.calls.length).toBe(2)
    expect(streamAssistantMock.mock.calls[1][0]).toBe('租户管理')

    wrapper.unmount()
  })

  it('回答结构化：出处菜单路径渲染成可点面包屑', async () => {
    const wrapper = mountCopilot()
    await nextTick()

    const textarea = wrapper.find('textarea')
    await textarea.setValue('租户怎么开通')
    const buttons = wrapper.findAll('button')
    await buttons[buttons.length - 1].trigger('click')
    await nextTick()
    captured.handlers!.onChunk('1. 先建租户\n2. 再配管理员')
    captured.handlers!.onMeta?.({
      citedKeys: [], citedEntryIds: ['FU-settings-tenants'], guardrailHit: false,
      citedMenuPaths: ['系统 → 租户管理']
    })
    captured.handlers!.onDone()
    await nextTick()

    expect(wrapper.text()).toContain('assistant.sidebar.pathLabel')
    expect(wrapper.text()).toContain('系统')
    expect(wrapper.text()).toContain('租户管理')
    expect(wrapper.find('.copilot-crumbs__sep').exists()).toBe(true)

    wrapper.unmount()
  })

  it('多轮上下文：三轮追问只带问题与单元 ID，不带答案正文', async () => {
    const wrapper = mountCopilot()
    await nextTick()

    const ask = async (q: string, meta: StreamMeta) => {
      const textarea = wrapper.find('textarea')
      await textarea.setValue(q)
      const buttons = wrapper.findAll('button')
      await buttons[buttons.length - 1].trigger('click')
      await nextTick()
      captured.handlers!.onChunk(`${q} 的回答正文（不得进入下轮上下文）`)
      captured.handlers!.onMeta?.(meta)
      captured.handlers!.onDone()
      await nextTick()
    }

    await ask('多租户怎么建', { citedKeys: [], citedEntryIds: [], guardrailHit: false, contextEntryIds: ['FU-settings-tenants'] })
    await ask('那企业版呢？', { citedKeys: [], citedEntryIds: [], guardrailHit: false, contextEntryIds: ['FU-settings-tenants'] })
    await ask('怎么开通？', { citedKeys: [], citedEntryIds: [], guardrailHit: false, contextEntryIds: ['FU-settings-tenants'] })

    expect(streamAssistantMock.mock.calls.length).toBe(3)
    const ctx = streamAssistantMock.mock.calls[2][3]
    expect(ctx.length).toBe(2) // 上限 3 轮，这里 3 轮时第 3 轮尚未完成
    expect(ctx.map((t: { question: string }) => t.question)).toEqual(['多租户怎么建', '那企业版呢？'])
    expect(ctx.every((t: { unitIds: string[] }) => t.unitIds.every(id => id.startsWith('FU-')))).toBe(true)
    expect(JSON.stringify(ctx)).not.toContain('回答正文')

    wrapper.unmount()
  })

  it('截图提问：识别结果回填输入框，由用户确认后再发送', async () => {
    recognizeMock.mockResolvedValue({ data: { success: true, data: { text: '403 forbidden: model not allowed' } } })
    const wrapper = mountCopilot()
    await nextTick()

    const file = new File(['screenshot'], 'error.png', { type: 'image/png' })
    const inputEl = wrapper.find('input[type="file"]').element as HTMLInputElement
    Object.defineProperty(inputEl, 'files', { value: [file], configurable: true })
    await wrapper.find('input[type="file"]').trigger('change')
    await new Promise(resolve => setTimeout(resolve, 20))
    await nextTick()

    expect(recognizeMock).toHaveBeenCalledTimes(1)
    expect(recognizeMock.mock.calls[0][0]).toMatch(/^data:image\/png;base64,/)
    expect((wrapper.find('textarea').element as HTMLTextAreaElement).value)
      .toBe('403 forbidden: model not allowed')
    // 识别只回填，不自动提问——避免误识别内容直接进问答与审计
    expect(streamAssistantMock).not.toHaveBeenCalled()

    wrapper.unmount()
  })

  it('会话历史：刷新后恢复最近消息，清空后不恢复', async () => {
    const first = mountCopilot()
    await nextTick()
    const textarea = first.find('textarea')
    await textarea.setValue('刷新前的问题')
    const buttons = first.findAll('button')
    await buttons[buttons.length - 1].trigger('click')
    await nextTick()
    captured.handlers!.onChunk('刷新前的回答')
    captured.handlers!.onDone()
    await nextTick()
    first.unmount()

    const stored = Object.keys(localStorage).filter(k => k.startsWith('trunkline_assistant_history_v1'))
    expect(stored.length).toBe(1)
    expect(JSON.parse(localStorage.getItem(stored[0])!).length).toBe(2)

    const second = mountCopilot()
    await nextTick()
    expect(second.text()).toContain('刷新前的问题')
    expect(second.text()).toContain('刷新前的回答')

    // 清空按钮：磁盘同步删除，再次挂载不应恢复
    const clearBtn = second.findAll('button').find(b => b.text().includes('assistant.sidebar.clear'))!
    await clearBtn.trigger('click')
    await nextTick()
    expect(localStorage.getItem(stored[0])).toBeNull()
    second.unmount()

    const third = mountCopilot()
    await nextTick()
    expect(third.text()).not.toContain('刷新前的问题')
    third.unmount()
  })

  it('会话历史按用户隔离：切换账号后不读取上一用户历史', async () => {
    const token = (sub: string) => `h.${btoa(JSON.stringify({ sub }))}.s`
    localStorage.setItem('admin_token', token('user-a'))

    const first = mountCopilot()
    await nextTick()
    const textarea = first.find('textarea')
    await textarea.setValue('A 的问题')
    const buttons = first.findAll('button')
    await buttons[buttons.length - 1].trigger('click')
    await nextTick()
    captured.handlers!.onChunk('A 的回答')
    captured.handlers!.onDone()
    await nextTick()
    first.unmount()

    localStorage.setItem('admin_token', token('user-b'))
    const second = mountCopilot()
    await nextTick()
    expect(second.text()).not.toContain('A 的问题')
    second.unmount()
  })
})
