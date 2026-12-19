<!--
  Copyright (c) 2026 Trunkline Team. All Rights Reserved.
  @author Trunkline Team
-->

<script setup lang="ts">
/**
 * 全局 Copilot 侧栏（方案 §3.3 ① / §3.3.2）。
 *
 * <p>自由文本问答，流式 Markdown 逐字渲染 + 流末出处 chip。会话内所有问答均保留可上翻，
 * 仅「清空」按钮手动清除（历史不传给后端，截断无收益反而让用户看不到刚问的问题）。
 * 不做多轮任务编排。</p>
 *
 * <p>渲染复用测试场 MarkdownRenderer（marked + highlight.js + DOMPurify 净化）：助手消息从
 * 第一个 chunk 起就走 Markdown，代码块/列表/表格实时获得排版；用户消息保持纯文本。</p>
 *
 * <p>出处 chip：配置键点击跳配置页并定位高亮；知识单元 ID 一期只出悬浮摘要
 * （静态 md 资源无详情端点，方案 §3.3.2 明确）。</p>
 */

import { computed, nextTick, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElButton, ElDrawer, ElIcon, ElTag, ElTooltip, ElPopover, ElInput } from 'element-plus'
import { Promotion, ChatDotRound } from '@element-plus/icons-vue'
import MarkdownRenderer from '@/views/playground/components/common/MarkdownRenderer.vue'
import {
  streamAssistant,
  type StreamHandle,
  type StreamMeta
} from '@/api/assistant'

interface Props {
  modelValue: boolean
  /** 页内入口带入的上下文（配置键/任务类型/预置问句），用于问句前缀、taskType 与自动提问。 */
  context?: { key?: string; taskType?: string; question?: string }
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
      answer.text = answer.text.trimEnd()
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

/**
 * 「改它会怎样」等入口带预置问句时自动提问——用户不必面对空白侧栏自己组织问题。
 * 每次 open() 都创建新的 context 对象，以对象引用判重：同一入口点击多次各自问一次，
 * 而从顶栏图标重新打开抽屉（context 未变）不会重发。合并观察 open 与 context，
 * 两个 prop 同一 patch 更新时无论先后到达都能触发。
 */
let askedContext: Props['context'] | null = null
watch(
  () => [props.modelValue, props.context] as const,
  ([open, ctx]) => {
    if (!open || !ctx?.question || askedContext === ctx) return
    askedContext = ctx
    send(ctx.question)
  },
  { immediate: true }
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
            <!-- 用户消息：纯文本，保留换行 -->
            <span v-if="msg.role === 'user'" class="copilot-msg__text">{{ displayText(msg) }}</span>
            <!-- 助手消息：流式全程 Markdown 渲染（复用测试场 MarkdownRenderer） -->
            <template v-else>
              <MarkdownRenderer
                v-if="msg.text"
                :content="msg.text"
                class="copilot-msg__markdown"
              />
              <!-- thinking 只在流进行中显示；流结束仍空文本说明 AI 零正文，不能永动卡在 thinking -->
              <span
                v-else-if="streaming"
                class="copilot-msg__text"
              >{{ t('assistant.sidebar.thinking') }}</span>
              <span v-else class="copilot-msg__text">{{ t('assistant.sidebar.emptyAnswer') }}</span>
            </template>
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

/* 抵消 Element Plus 的 .el-button+.el-button{margin-left:12px}：
   纵向 flex 里该规则会把第 2 个起的 chip 逐个右移，形成阶梯错位。
   双 class 选择器特异性 (0,3,0) 高于库规则的 (0,2,0)，无需 !important。 */
.copilot-suggestions .copilot-chip {
  margin-left: 0;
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

/* 流式 Markdown 排版：复用测试场 MarkdownRenderer 样式，收窄间距适配 440px 抽屉 */
.copilot-msg__markdown {
  word-break: break-word;
}

.copilot-msg__markdown :deep(p) {
  margin: 0.4em 0;
}

.copilot-msg__markdown :deep(p:first-child) {
  margin-top: 0;
}

.copilot-msg__markdown :deep(p:last-child) {
  margin-bottom: 0;
}

.copilot-msg__markdown :deep(pre) {
  max-width: 100%;
  overflow-x: auto;
  font-size: 12px;
}

.copilot-msg__markdown :deep(table) {
  display: block;
  max-width: 100%;
  overflow-x: auto;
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
</style>
