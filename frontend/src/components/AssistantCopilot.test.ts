// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick } from 'vue'
import { mount } from '@vue/test-utils'
import AssistantCopilot from './AssistantCopilot.vue'
import type { StreamHandlers } from '@/api/assistant'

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

vi.mock('@/api/assistant', () => ({
  streamAssistant: streamAssistantMock
}))

vi.mock('vue-i18n', () => ({
  useI18n: () => ({ t: (key: string) => key })
}))

vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() })
}))

vi.mock('@element-plus/icons-vue', () => ({
  Promotion: { template: '<span />' },
  ChatDotRound: { template: '<span />' }
}))

const DivStub = defineComponent({ template: '<div><slot name="header" /><slot /></div>' })
const ButtonStub = defineComponent({ template: '<button><slot /></button>' })
const SpanStub = defineComponent({ template: '<span><slot /></span>' })
const InputStub = defineComponent({
  props: ['modelValue'],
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
    streamAssistantMock.mockImplementation(
      (_question: string, _taskType: string | undefined, handlers: StreamHandlers) => {
        captured.handlers = handlers
        return { abort: vi.fn(), promise: Promise.resolve() }
      }
    )
    document.body.innerHTML = ''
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
      expect.anything()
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
})
