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

vi.mock('@/api/assistant', () => ({
  streamAssistant: (_question: string, _taskType: string | undefined, handlers: StreamHandlers) => {
    captured.handlers = handlers
    return { abort: vi.fn(), promise: Promise.resolve() }
  }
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
const InputStub = defineComponent({ template: '<textarea />' })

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
})
