// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import AssistantContextHint from './AssistantContextHint.vue'

const { openMock } = vi.hoisted(() => ({ openMock: vi.fn() }))

vi.mock('@/composables/useCopilot', () => ({
  useCopilot: () => ({ open: openMock, enabled: { value: true } })
}))

vi.mock('vue-i18n', () => ({
  useI18n: () => ({ t: (key: string) => key })
}))

vi.mock('@element-plus/icons-vue', () => ({
  ChatDotRound: { template: '<span />' }
}))

describe('AssistantContextHint 场景主动提示', () => {
  beforeEach(() => openMock.mockClear())

  it('点击后打开 Copilot 并带入场景预置问句', async () => {
    const wrapper = mount(AssistantContextHint, {
      props: { question: '我的额度是怎么算的？' },
      global: {
        stubs: {
          ElButton: { template: '<button><slot /></button>' },
          ElIcon: { template: '<span><slot /></span>' }
        }
      }
    })
    await wrapper.trigger('click')
    expect(openMock).toHaveBeenCalledWith({
      question: '我的额度是怎么算的？',
      taskType: 'config-qa'
    })
    expect(wrapper.text()).toContain('assistant.hint.label')
  })
})
