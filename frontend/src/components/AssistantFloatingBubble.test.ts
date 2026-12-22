// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import AssistantFloatingBubble from './AssistantFloatingBubble.vue'
import { useCopilot } from '@/composables/useCopilot'

/**
 * 悬浮气泡回归：点击（位移 < 阈值）打开 Copilot 侧栏；拖动（位移 >= 阈值）
 * 只换位不触发打开，且位置持久化到 localStorage。
 */

vi.mock('vue-i18n', () => ({
  useI18n: () => ({ t: (key: string) => key })
}))

vi.mock('@element-plus/icons-vue', () => ({
  ChatDotRound: { template: '<span />' }
}))

const IconStub = { template: '<span><slot /></span>' }

function pointerEvent(type: string, x: number, y: number): Event {
  // jsdom 可能无 PointerEvent 构造器，用 MouseEvent 顶替（Vue 按事件名监听，行为一致）
  try {
    return new MouseEvent(type, { bubbles: true, clientX: x, clientY: y })
  } catch {
    const e = new Event(type, { bubbles: true })
    Object.assign(e, { clientX: x, clientY: y })
    return e
  }
}

async function mountBubble() {
  const wrapper = mount(AssistantFloatingBubble, {
    attachTo: document.body,
    global: { stubs: { ElIcon: IconStub } }
  })
  await wrapper.vm.$nextTick()
  return wrapper
}

/** test-utils 的 trigger 给 clientX 赋值会撞 jsdom 只读 getter，改走原生 dispatchEvent。 */
function fire(el: Element, type: string, x: number, y: number) {
  el.dispatchEvent(pointerEvent(type, x, y))
}

describe('AssistantFloatingBubble', () => {
  beforeEach(() => {
    localStorage.clear()
    useCopilot().visible.value = false
  })

  it('点击（无位移）打开 Copilot 侧栏', async () => {
    const wrapper = await mountBubble()
    const fab = wrapper.find('.ai-fab')
    fire(fab.element, 'pointerdown', 100, 100)
    fire(fab.element, 'pointerup', 100, 100)
    await wrapper.vm.$nextTick()
    expect(useCopilot().visible.value).toBe(true)
    wrapper.unmount()
  })

  it('拖动换位不打开侧栏，且位置持久化', async () => {
    const wrapper = await mountBubble()
    const fab = wrapper.find('.ai-fab')
    fire(fab.element, 'pointerdown', 100, 100)
    fire(fab.element, 'pointermove', 40, 500)
    fire(fab.element, 'pointerup', 40, 500)
    await wrapper.vm.$nextTick()
    expect(useCopilot().visible.value).toBe(false)
    const saved = JSON.parse(localStorage.getItem('trunkline.assistant.bubble.pos') || '{}')
    expect(saved.x).toBeGreaterThan(0)
    expect(saved.y).toBeGreaterThan(0)
    wrapper.unmount()
  })

  it('默认位置落在视口内（右下角区域）', async () => {
    const wrapper = await mountBubble()
    const style = wrapper.find('.ai-fab').attributes('style') || ''
    const left = Number(/left:\s*(\d+)px/.exec(style)?.[1])
    const top = Number(/top:\s*(\d+)px/.exec(style)?.[1])
    expect(left).toBeGreaterThan(window.innerWidth - 120)
    expect(top).toBeGreaterThan(window.innerHeight - 200)
    wrapper.unmount()
  })

  it('无障碍：气泡有 aria-label，Enter/空格键盘可打开侧栏', async () => {
    const wrapper = await mountBubble()
    const fab = wrapper.find('.ai-fab')
    expect(fab.attributes('aria-label')).toBe('assistant.open')
    await fab.trigger('keydown.enter')
    expect(useCopilot().visible.value).toBe(true)
    useCopilot().visible.value = false
    await fab.trigger('keydown.space')
    expect(useCopilot().visible.value).toBe(true)
    wrapper.unmount()
  })
})
