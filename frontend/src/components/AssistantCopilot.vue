<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->

<script setup lang="ts">
/**
 * 全局 Copilot 侧栏（方案 §3.3 ① / §3.3.2）。
 *
 * <p>自由文本问答，流式逐字渲染 + 流末出处 chip；仅保留最近 1-2 轮上下文做指代消解，
 * 不做多轮任务编排。所有失败态都在气泡内显示文案，不弹 error toast（体验优先）。</p>
 *
 * <p>出处 chip：配置键点击跳配置页并定位高亮；知识单元 ID 一期只出悬浮摘要
 * （静态 md 资源无详情端点，方案 §3.3.2 明确）。</p>
 */

import { computed, nextTick, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElButton, ElDrawer, ElIcon, ElTag, ElTooltip, ElPopover, ElInput } from 'element-plus'
import { Promotion, ChatDotRound } from '@element-plus/icons-vue'
import {
  streamAssistant,
  type StreamHandle,
  type StreamMeta
} from '@/api/assistant'

interface Props {
  modelValue: boolean
  /** 页内入口带入的上下文（配置键/任务类型），用于问句前缀与 taskType。 */
  context?: { key?: string; taskType?: string }
}

const props = withDefaults(defineProps<Props>(), {
  context: () => ({})
})
const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
}>()

const { t } = useI18n()
const router = useRouter()

interface ChatMessage {
  id: number
  role: 'user' | 'assistant'
  text: string
  meta?: StreamMeta
  errorKind?: string
}

const visible = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v)
})

const messages = ref<ChatMessage[]>([])
const input = ref('')
const streaming = ref(false)
const scrollRef = ref<HTMLElement | null>(null)
let seq = 0
let handle: StreamHandle | null = null

const suggestions = computed(() => [
  t('assistant.sidebar.suggestions.nonDefault'),
  t('assistant.sidebar.suggestions.capabilityFloor'),
  t('assistant.sidebar.suggestions.onboarding'),
  t('assistant.sidebar.suggestions.providerFlow')
])

/** 只保留最近 4 条（2 轮问答）用于指代消解，避免上下文膨胀。 */
const trimHistory = () => {
  if (messages.value.length > 4) {
    messages.value = messages.value.slice(-4)
  }
}

const scrollToBottom = () => {
  void nextTick(() => {
    const el = scrollRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

const stop = () => {
  handle?.abort()
  handle = null
  streaming.value = false
}

const clear = () => {
  stop()
  messages.value = []
}

const send = (override?: string) => {
  const question = (override ?? input.value).trim()
  if (!question || streaming.value) return
  input.value = ''

  const key = props.context?.key
  const prefixed = key ? `关于配置键 ${key}：${question}` : question
  messages.value.push({ id: ++seq, role: 'user', text: question })
  // 关键：必须用 reactive 包一层再 push。ref 数组内部存原始对象，直接 push 普通对象后，
  // 局部变量 answer 指向的是原始对象（非 proxy），onChunk 里 `answer.text += text` 不会
  // 触发视图更新——只有流末 streaming.value=false 触发重渲染时才一次性显示完整文本。
  // reactive() 让 answer 本身就是 proxy，逐 chunk 追加即时反映到 DOM（打字效果）。
  const answer: ChatMessage = reactive({ id: ++seq, role: 'assistant', text: '' })
  messages.value.push(answer)
  trimHistory()
  scrollToBottom()
  streaming.value = true

  handle = streamAssistant(prefixed, props.context?.taskType || 'config-qa', {
    onChunk: (text) => {
      answer.text += text
      scrollToBottom()
    },
    onMeta: (meta) => {
      answer.meta = meta
    },
    onDone: () => {
      streaming.value = false
      handle = null
      scrollToBottom()
    },
    onError: (message, kind) => {
      answer.text = answer.text ? `${answer.text}\n\n${message}` : message
      answer.errorKind = kind
      streaming.value = false
      handle = null
      scrollToBottom()
    }
  })
}

/** 配置键 chip → 配置页定位（节降键/assistant 键都落到全局配置页的对应分区）。 */
const openKey = (key: string) => {
  const tab = key.includes('assistant') ? 'assistant' : 'savings'
  void router.push({ path: '/settings/global', query: { tab, key } })
  visible.value = false
}

/** 完整键缩短展示（chip 宽度有限，"来源：配置键" tooltip 里保留完整值）。 */
const shortKey = (key: string) => {
  const parts = key.split('.')
  return parts.length > 2 ? parts.slice(-2).join('.') : key
}

const displayText = (msg: ChatMessage) => msg.text || (streaming.value ? t('assistant.sidebar.thinking') : '')

watch(
  () => props.modelValue,
  (open) => {
    if (!open) stop()
  }
)
</script>

<template>
  <el-drawer
    v-model="visible"
    :title="t('assistant.title')"
    direction="rtl"
    size="440px"
    :modal="false"
    :close-on-click-modal="false"
    :with-header="true"
    class="copilot-drawer"
  >
    <template #header>
      <div class="copilot-header">
        <div class="copilot-header__title">
          <el-icon :size="18"><ChatDotRound /></el-icon>
          <span>{{ t('assistant.title') }}</span>
        </div>
        <div class="copilot-header__sub">{{ t('assistant.sidebar.subtitle') }}</div>
      </div>
    </template>

    <div class="copilot-body">
      <div ref="scrollRef" class="copilot-messages">
        <div v-if="messages.length === 0" class="copilot-welcome">
          <p>{{ t('assistant.sidebar.welcome') }}</p>
          <div class="copilot-suggestions">
            <el-button
              v-for="s in suggestions"
              :key="s"
              size="small"
              round
              class="copilot-chip"
              @click="send(s)"
            >
              {{ s }}
            </el-button>
          </div>
        </div>

        <div
          v-for="msg in messages"
          :key="msg.id"
          class="copilot-msg"
          :class="`copilot-msg--${msg.role}`"
        >
          <div class="copilot-msg__bubble">
            <span class="copilot-msg__text">{{ displayText(msg) }}</span>
            <span v-if="streaming && msg.role === 'assistant' && !msg.text" class="copilot-cursor" />
            <div
              v-if="msg.role === 'assistant' && msg.meta"
              class="copilot-sources"
            >
              <template v-if="msg.meta.citedKeys.length || msg.meta.citedEntryIds.length">
                <span class="copilot-sources__label">{{ t('assistant.sidebar.sourceLabel') }}</span>
                <el-tooltip
                  v-for="key in msg.meta.citedKeys"
                  :key="key"
                  :content="key + ' · ' + t('assistant.sidebar.sourceKey')"
                  placement="top"
                >
                  <el-tag size="small" class="copilot-source-chip" @click="openKey(key)">
                    {{ shortKey(key) }}
                  </el-tag>
                </el-tooltip>
                <el-popover
                  v-for="id in msg.meta.citedEntryIds"
                  :key="id"
                  placement="top"
                  trigger="hover"
                  :width="260"
                >
                  <template #reference>
                    <el-tag size="small" type="info" class="copilot-source-chip">{{ id }}</el-tag>
                  </template>
                  <div class="copilot-source-card">
                    <strong>{{ t('assistant.sidebar.sourceEntry') }}</strong>
                    <div>{{ id }}</div>
                  </div>
                </el-popover>
              </template>
              <span v-else class="copilot-sources__empty">{{ t('assistant.sidebar.answerBadge') }}</span>
              <span v-if="msg.meta?.guardrailHit" class="copilot-sources__warn">
                {{ t('assistant.sidebar.guardrailHint') }}
              </span>
            </div>
          </div>
        </div>
      </div>

      <div class="copilot-composer">
        <el-input
          v-model="input"
          type="textarea"
          :rows="2"
          resize="none"
          :placeholder="t('assistant.sidebar.placeholder')"
          :disabled="streaming"
          @keydown.enter.exact.prevent="send()"
        />
        <div class="copilot-composer__actions">
          <span class="copilot-composer__hint">{{ t('assistant.sidebar.contextHint') }}</span>
          <el-button v-if="messages.length" text size="small" @click="clear">
            {{ t('assistant.sidebar.clear') }}
          </el-button>
          <el-button v-if="streaming" size="small" @click="stop">
            {{ t('assistant.sidebar.stop') }}
          </el-button>
          <el-button v-else type="primary" size="small" :disabled="!input.trim()" @click="send()">
            <el-icon><Promotion /></el-icon>
            {{ t('assistant.sidebar.send') }}
          </el-button>
        </div>
      </div>
    </div>
  </el-drawer>
</template>

<style scoped>
.copilot-header__title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 16px;
  font-weight: 600;
}

.copilot-header__sub {
  margin-top: 4px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  font-weight: 400;
}

.copilot-body {
  display: flex;
  flex-direction: column;
  height: 100%;
  overflow: hidden;
}

.copilot-messages {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px 12px 16px;
}

.copilot-welcome {
  padding: 12px 8px;
  color: var(--el-text-color-regular);
  font-size: 13px;
  line-height: 1.8;
}

.copilot-suggestions {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  margin-top: 12px;
}

.copilot-chip {
  max-width: 100%;
  white-space: normal;
  height: auto;
  padding: 6px 12px;
}

.copilot-msg {
  display: flex;
  margin: 10px 0;
}

.copilot-msg--user {
  justify-content: flex-end;
}

.copilot-msg__bubble {
  max-width: 92%;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--el-fill-color-light);
  font-size: 13px;
  line-height: 1.75;
}

.copilot-msg--user .copilot-msg__bubble {
  background: var(--el-color-primary-light-9);
}

.copilot-msg__text {
  white-space: pre-wrap;
  word-break: break-word;
}

.copilot-cursor {
  display: inline-block;
  width: 6px;
  height: 14px;
  margin-left: 2px;
  background: var(--el-color-primary);
  animation: copilot-blink 1s steps(2) infinite;
  vertical-align: -2px;
}

@keyframes copilot-blink {
  50% { opacity: 0; }
}

.copilot-sources {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.copilot-sources__label,
.copilot-sources__empty {
  color: var(--el-text-color-secondary);
  font-size: 11px;
}

.copilot-sources__warn {
  width: 100%;
  color: var(--el-color-warning);
  font-size: 11px;
}

.copilot-source-chip {
  cursor: pointer;
}

.copilot-source-card {
  font-size: 12px;
  line-height: 1.7;
}

.copilot-composer {
  flex-shrink: 0;
  padding: 10px 0 4px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.copilot-composer__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
}

.copilot-composer__hint {
  flex: 1;
  color: var(--el-text-color-secondary);
  font-size: 11px;
}
</style>
