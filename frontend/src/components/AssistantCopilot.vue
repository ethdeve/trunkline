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

import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElButton, ElDrawer, ElIcon, ElTag, ElTooltip, ElPopover, ElInput, ElMessage } from 'element-plus'
import { Promotion, ChatDotRound, CopyDocument, Refresh, Picture, Microphone } from '@element-plus/icons-vue'
import MarkdownRenderer from '@/views/playground/components/common/MarkdownRenderer.vue'
import { flattenMenuItems, type MenuItem } from '@/config/menu'
import { copyToClipboard } from '@/utils/clipboard'
import { createSpeechRecognition, type SpeechRecognitionLike } from '@/utils/speech'
import {
  streamAssistant,
  recognizeAssistantImage,
  type StreamHandle,
  type StreamMeta,
  type StreamSuggestion,
  type ConversationTurn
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

const { t, locale } = useI18n()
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

/**
 * P1 会话历史（§4.4）：最近 20 条消息存 localStorage，按租户/用户隔离键。
 *
 * <p>只存已结束的消息（onDone / onError / 手动停止），流式中的半成品不落盘；
 * 不上送后端、不进审计。身份变化（切换账号/租户、退出登录）时内存与磁盘一起清。</p>
 */
const HISTORY_KEY_PREFIX = 'trunkline_assistant_history_v1'
const HISTORY_LIMIT = 20

const historyIdentity = (): string => {
  const tenant = localStorage.getItem('trunkline_tenant_id') || 'default'
  let user = 'anonymous'
  const token = localStorage.getItem('admin_token')
  if (token) {
    try {
      const seg = token.split('.')[1]
      if (seg) {
        const payload = JSON.parse(atob(seg.replace(/-/g, '+').replace(/_/g, '/'))) as Record<string, unknown>
        user = String(payload.sub || payload.userId || payload.username || payload.name || 'anonymous')
      }
    } catch {
      // 非 JWT 形态 token：退化为 token 本身作身份后缀（仍按用户隔离）
      user = token.slice(0, 32)
    }
  }
  return `${tenant}::${user}`
}

const historyKey = () => `${HISTORY_KEY_PREFIX}:${encodeURIComponent(historyIdentity())}`

const restoreHistory = (): ChatMessage[] => {
  try {
    const raw = localStorage.getItem(historyKey())
    if (!raw) return []
    const parsed = JSON.parse(raw) as ChatMessage[]
    if (!Array.isArray(parsed)) return []
    return parsed
      .filter(m => m && (m.role === 'user' || m.role === 'assistant')
        && typeof m.text === 'string' && Number.isFinite(m.id))
      .slice(-HISTORY_LIMIT)
      .map(m => ({ ...m }))
  } catch {
    return []
  }
}

const persistHistory = () => {
  try {
    const rows = messages.value.slice(-HISTORY_LIMIT).map(m => ({
      id: m.id,
      role: m.role,
      text: m.text,
      ...(m.meta ? { meta: m.meta } : {}),
      ...(m.errorKind ? { errorKind: m.errorKind } : {})
    }))
    localStorage.setItem(historyKey(), JSON.stringify(rows))
  } catch {
    // 隐私模式 / 配额满：历史丢失不影响问答主链路
  }
}

const clearPersistedHistory = () => {
  try {
    localStorage.removeItem(historyKey())
  } catch {
    // 同上：存储不可用时忽略
  }
}

const messages = ref<ChatMessage[]>([])
const input = ref('')
const streaming = ref(false)
const copiedId = ref<number | null>(null)
let copyTimer: ReturnType<typeof setTimeout> | null = null
const scrollRef = ref<HTMLElement | null>(null)
const fileInputRef = ref<HTMLInputElement | null>(null)
const recognizing = ref(false)
const speeching = ref(false)
const imagePreview = ref('')
const speechSupported = ref(false)
let recognition: SpeechRecognitionLike | null = null
let seq = 0
let handle: StreamHandle | null = null
let loadedIdentity = ''

const loadForCurrentIdentity = () => {
  const identity = historyIdentity()
  if (identity === loadedIdentity) return
  loadedIdentity = identity
  const restored = restoreHistory()
  messages.value = restored
  seq = restored.reduce((max, m) => Math.max(max, m.id), 0)
  if (restored.length) void nextTick(scrollToBottom)
}

loadForCurrentIdentity()

/** 跨标签登录/登出：storage 事件在家门口把另一标签的历史清掉。 */
const onStorageChange = (e: StorageEvent) => {
  if (e.key === 'admin_token' || e.key === 'trunkline_tenant_id' || e.key === historyKey()) {
    stop()
    messages.value = []
    seq = 0
    clearPersistedHistory()
  }
}
onMounted(() => {
  window.addEventListener('storage', onStorageChange)
  recognition = createSpeechRecognition()
  speechSupported.value = recognition !== null
  if (recognition) {
    recognition.lang = locale.value === 'en-US' ? 'en-US' : 'zh-CN'
    recognition.continuous = false
    recognition.interimResults = false
    recognition.onresult = (e) => {
      const text = e.results?.[0]?.[0]?.transcript?.trim() || ''
      if (text) {
        input.value = input.value ? `${input.value} ${text}` : text
        ElMessage.success(t('assistant.sidebar.speechRecognized'))
      }
    }
    recognition.onerror = () => ElMessage.warning(t('assistant.sidebar.speechFailed'))
    recognition.onend = () => { speeching.value = false }
  }
})
onUnmounted(() => {
  window.removeEventListener('storage', onStorageChange)
  try { recognition?.stop() } catch { /* 未启动时 stop 无害 */ }
  recognition = null
  if (copyTimer !== null) clearTimeout(copyTimer)
})

const lastAssistant = computed(() => {
  for (let i = messages.value.length - 1; i >= 0; i--) {
    if (messages.value[i].role === 'assistant') return messages.value[i]
  }
  return null
})

const lastUserQuestion = computed(() => {
  for (let i = messages.value.length - 1; i >= 0; i--) {
    if (messages.value[i].role === 'user') return messages.value[i].text
  }
  return ''
})

const suggestions = computed(() => [
  t('assistant.sidebar.suggestions.nonDefault'),
  t('assistant.sidebar.suggestions.capabilityFloor'),
  t('assistant.sidebar.suggestions.onboarding'),
  t('assistant.sidebar.suggestions.providerFlow')
])

function scrollToBottom() {
  void nextTick(() => {
    const el = scrollRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

const stop = () => {
  if (handle) {
    handle.abort()
    handle = null
    streaming.value = false
    persistHistory()
  }
}

const clear = () => {
  stop()
  messages.value = []
  clearPersistedHistory()
}

/**
 * P1 多轮上下文（§4.5）：最近 3 轮「用户问题 + 命中单元 ID」。
 *
 * <p>只取上下文 ID 与问题文本，绝不取答案正文；越界单元的 ID 也带（服务端每轮重新过滤）。
 * 恢复的会话历史里 meta 仍在，刷新后追问照样连贯。</p>
 */
const conversationContext = (): ConversationTurn[] => {
  const turns: ConversationTurn[] = []
  const msgs = messages.value
  for (let i = msgs.length - 1; i >= 0 && turns.length < 3; i--) {
    const msg = msgs[i]
    if (msg.role !== 'assistant' || !msg.meta) continue
    const question = i > 0 && msgs[i - 1].role === 'user' ? msgs[i - 1].text : ''
    if (!question) continue
    const ids = msg.meta.contextEntryIds?.length
      ? msg.meta.contextEntryIds
      : msg.meta.citedEntryIds
    turns.push({ question, unitIds: ids.slice(0, 3) })
  }
  return turns.reverse()
}

const runStream = (question: string, answer: ChatMessage, taskType?: string) => {
  const key = props.context?.key
  const prefixed = key ? `关于配置键 ${key}：${question}` : question
  const context = conversationContext()
  scrollToBottom()
  streaming.value = true

  handle = streamAssistant(
    prefixed,
    taskType || props.context?.taskType || 'config-qa',
    {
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
        persistHistory()
        scrollToBottom()
      },
      onError: (message, kind) => {
        answer.text = answer.text ? `${answer.text}\n\n${message}` : message
        answer.errorKind = kind
        streaming.value = false
        handle = null
        persistHistory()
        scrollToBottom()
      }
    },
    context,
    locale.value === 'en-US' ? 'en' : 'zh'
  )
}

const send = (override?: string) => {
  const question = (override ?? input.value).trim()
  if (!question || streaming.value) return
  input.value = ''

  messages.value.push({ id: ++seq, role: 'user', text: question })
  // 关键：必须用 reactive 包一层再 push。ref 数组内部存原始对象，直接 push 普通对象后，
  // 局部变量 answer 指向的是原始对象（非 proxy），onChunk 里 `answer.text += text` 不会
  // 触发视图更新——只有流末 streaming.value=false 触发重渲染时才一次性显示完整文本。
  // reactive() 让 answer 本身就是 proxy，逐 chunk 追加即时反映到 DOM（打字效果）。
  const answer: ChatMessage = reactive({ id: ++seq, role: 'assistant', text: '' })
  messages.value.push(answer)
  runStream(question, answer)
}

/** 重新生成：复用同一 answerId（2026-12-22 决策②），原问题保留、清空旧答案后重新流式填充。 */
const regenerate = () => {
  if (streaming.value) return
  const answer = lastAssistant.value
  const question = lastUserQuestion.value
  if (!answer || !question) return
  answer.text = ''
  answer.meta = undefined
  answer.errorKind = undefined
  runStream(question, answer)
}

/** 一键复制原始 Markdown 源码（R15）。 */
const copyAnswer = async (msg: ChatMessage) => {
  if (!msg.text) return
  const ok = await copyToClipboard(msg.text)
  if (!ok) return
  copiedId.value = msg.id
  if (copyTimer !== null) clearTimeout(copyTimer)
  copyTimer = setTimeout(() => { copiedId.value = null }, 2000)
}

/**
 * P2 语音输入：点一次开始、再点停止；只回填输入框，用户确认后再发送。
 * 浏览器不支持时不渲染按钮（speechSupported=false）。
 */
const toggleSpeech = () => {
  if (!recognition || !speechSupported.value || streaming.value) return
  if (speeching.value) {
    recognition.stop()
    speeching.value = false
    return
  }
  try {
    recognition.lang = locale.value === 'en-US' ? 'en-US' : 'zh-CN'
    recognition.start()
    speeching.value = true
  } catch {
    speeching.value = false
    ElMessage.warning(t('assistant.sidebar.speechFailed'))
  }
}

/**
 * P1 截图提问：读成 data URI → 后端多模态识别 → 文字回填输入框。
 *
 * <p>识别结果只回填、不自动发问：用户可先核对 OCR 文字再发送，避免误识别的内容
 * 直接进问答链路和审计。识别失败/非多模态模型给明确提示，引导手动输入。</p>
 */
const onImagePicked = async (event: Event) => {
  const inputEl = event.target as HTMLInputElement
  const file = inputEl.files?.[0]
  inputEl.value = '' // 允许连续选同一张图重识
  if (!file || recognizing.value || streaming.value) return
  if (file.size > 2 * 1024 * 1024) {
    ElMessage.warning(t('assistant.sidebar.imageTooLarge'))
    return
  }
  recognizing.value = true
  try {
    const dataUri = await new Promise<string>((resolve, reject) => {
      const reader = new FileReader()
      reader.onload = () => resolve(String(reader.result || ''))
      reader.onerror = () => reject(new Error('read failed'))
      reader.readAsDataURL(file)
    })
    imagePreview.value = dataUri
    const res = await recognizeAssistantImage(dataUri)
    const text = res.data?.data?.text?.trim() || ''
    if (text) {
      input.value = input.value ? `${input.value}\n${text}` : text
      ElMessage.success(t('assistant.sidebar.imageRecognized'))
    } else {
      ElMessage.warning(t('assistant.sidebar.imageNoText'))
    }
  } catch {
    ElMessage.warning(t('assistant.sidebar.imageFailed'))
  } finally {
    recognizing.value = false
  }
}

/** 人工登记的中文菜单路径 → 实际路由；映射不到返回空串（不渲染死按钮）。 */
const menuRoute = (menuPath?: string): string => {
  if (!menuPath) return ''
  const segs = menuPath.split('→').map(s => s.trim()).filter(Boolean)
  const items = flattenMenuItems()
  const match = (seg: string): MenuItem | undefined =>
    items.find(i => t(i.title) === seg || i.title === seg)
  for (const seg of segs) {
    const hit = match(seg)
    if (hit) return hit.path
  }
  return ''
}

const openMenuPath = (menuPath?: string) => {
  const path = menuRoute(menuPath)
  if (!path) return
  visible.value = false
  void router.push(path)
}

/**
 * P1 回答结构化：菜单路径切成面包屑段，逐段渲染；能映射到路由的段可点跳转。
 *
 * <p>路径只来自 meta.citedMenuPaths（index.yml 人工登记），不解析模型自由文本，
 * 避免模型编造的路径变成可点入口。映射不到的段只做文字展示。</p>
 */
interface Crumb { label: string; path: string }

const breadcrumbs = (meta?: StreamMeta): Crumb[] => {
  if (!meta?.citedMenuPaths?.length) return []
  const out: Crumb[] = []
  const seen = new Set<string>()
  for (const raw of meta.citedMenuPaths) {
    if (!raw || raw.startsWith('（')) continue
    for (const label of raw.split('→').map(s => s.trim()).filter(Boolean)) {
      const key = label.toLowerCase()
      if (seen.has(key)) continue
      seen.add(key)
      out.push({ label, path: menuRoute(label) })
    }
  }
  return out
}

const askSuggestion = (s: StreamSuggestion) => {
  if (!streaming.value) send(s.question)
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
    else loadForCurrentIdentity()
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
      <div ref="scrollRef" class="copilot-messages" role="log" aria-live="polite" :aria-label="t('assistant.sidebar.messageLog')">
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
                  v-for="(id, idx) in msg.meta.citedEntryIds"
                  :key="id"
                  placement="top"
                  trigger="hover"
                  :width="280"
                >
                  <template #reference>
                    <el-tag size="small" type="info" class="copilot-source-chip">
                      {{ msg.meta.citedTitles?.[idx] || id }}
                    </el-tag>
                  </template>
                  <div class="copilot-source-card">
                    <strong>{{ msg.meta.citedTitles?.[idx] || id }}</strong>
                    <p v-if="msg.meta.citedSummaries?.[idx]" class="copilot-source-card__summary">
                      {{ msg.meta.citedSummaries[idx] }}
                    </p>
                    <div v-if="msg.meta.citedMenuPaths?.[idx]" class="copilot-source-card__path">
                      {{ msg.meta.citedMenuPaths[idx] }}
                    </div>
                    <el-button
                      v-if="menuRoute(msg.meta.citedMenuPaths?.[idx])"
                      text
                      size="small"
                      type="primary"
                      @click="openMenuPath(msg.meta.citedMenuPaths?.[idx])"
                    >
                      {{ t('assistant.sidebar.goToPage') }}
                    </el-button>
                  </div>
                </el-popover>
              </template>
              <span v-else class="copilot-sources__empty">{{ t('assistant.sidebar.answerBadge') }}</span>
              <span v-if="msg.meta?.guardrailHit" class="copilot-sources__warn">
                {{ t('assistant.sidebar.guardrailHint') }}
              </span>
            </div>
            <div v-if="msg.role === 'assistant' && breadcrumbs(msg.meta).length" class="copilot-crumbs">
              <span class="copilot-crumbs__label">{{ t('assistant.sidebar.pathLabel') }}</span>
              <template v-for="(crumb, ci) in breadcrumbs(msg.meta)" :key="crumb.label + ci">
                <span v-if="ci" class="copilot-crumbs__sep">›</span>
                <button
                  v-if="crumb.path"
                  type="button"
                  class="copilot-crumbs__link"
                  @click="openMenuPath(crumb.label)"
                >{{ crumb.label }}</button>
                <span v-else class="copilot-crumbs__text">{{ crumb.label }}</span>
              </template>
            </div>
            <div v-if="msg.role === 'assistant' && msg.text" class="copilot-msg__actions">
              <el-button text size="small" @click="copyAnswer(msg)">
                <el-icon><CopyDocument /></el-icon>
                {{ copiedId === msg.id ? t('assistant.sidebar.copied') : t('assistant.sidebar.copy') }}
              </el-button>
              <el-button
                v-if="msg.id === lastAssistant?.id && !streaming"
                text
                size="small"
                @click="regenerate"
              >
                <el-icon><Refresh /></el-icon>
                {{ t('assistant.sidebar.regenerate') }}
              </el-button>
            </div>
            <div
              v-if="msg.role === 'assistant' && msg.meta?.suggestions?.length"
              class="copilot-candidates"
            >
              <div class="copilot-candidates__title">{{ t('assistant.sidebar.candidateTitle') }}</div>
              <div
                v-for="s in msg.meta.suggestions"
                :key="s.question"
                class="copilot-candidate"
              >
                <el-button text size="small" type="primary" @click="askSuggestion(s)">
                  {{ s.title }}
                </el-button>
                <el-button
                  v-if="menuRoute(s.menuPath)"
                  text
                  size="small"
                  @click="openMenuPath(s.menuPath)"
                >
                  {{ t('assistant.sidebar.goToPage') }}
                </el-button>
                <span v-if="s.menuPath" class="copilot-candidate__path">{{ s.menuPath }}</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div class="copilot-composer">
        <input
          ref="fileInputRef"
          type="file"
          accept="image/png,image/jpeg,image/webp"
          class="copilot-file-input"
          :disabled="streaming || recognizing"
          @change="onImagePicked"
        />
        <div v-if="imagePreview" class="copilot-image-preview">
          <img :src="imagePreview" :alt="t('assistant.sidebar.imagePreview')" />
          <button type="button" class="copilot-image-preview__clear" @click="imagePreview = ''">×</button>
        </div>
        <el-input
          v-model="input"
          type="textarea"
          :rows="2"
          resize="none"
          :placeholder="t('assistant.sidebar.placeholder')"
          :disabled="streaming"
          :aria-label="t('assistant.sidebar.placeholder')"
          @keydown.enter.exact.prevent="send()"
          @keydown.esc.stop="visible = false"
        />
        <div class="copilot-composer__actions">
          <el-button
            v-if="speechSupported && !streaming"
            text
            size="small"
            :disabled="speeching"
            :aria-label="t('assistant.sidebar.speechButton')"
            @click="toggleSpeech"
          >
            <el-icon><Microphone /></el-icon>
            {{ speeching ? t('assistant.sidebar.speechListening') : t('assistant.sidebar.speechButton') }}
          </el-button>
          <el-button
            v-if="!streaming"
            text
            size="small"
            :disabled="recognizing"
            :aria-label="t('assistant.sidebar.imageButton')"
            @click="fileInputRef?.click()"
          >
            <el-icon><Picture /></el-icon>
            {{ recognizing ? t('assistant.sidebar.imageRecognizing') : t('assistant.sidebar.imageButton') }}
          </el-button>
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

.copilot-source-card__summary {
  margin: 4px 0;
  color: var(--el-text-color-regular);
}

.copilot-source-card__path {
  margin-bottom: 4px;
  color: var(--el-text-color-secondary);
  font-size: 11px;
}

.copilot-msg__actions {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 4px;
}

.copilot-crumbs {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  margin-top: 8px;
  font-size: 11px;
}

.copilot-crumbs__label {
  color: var(--el-text-color-secondary);
  margin-right: 2px;
}

.copilot-crumbs__sep {
  color: var(--el-text-color-placeholder);
}

.copilot-crumbs__link {
  border: 0;
  padding: 0;
  background: none;
  color: var(--el-color-primary);
  font-size: inherit;
  cursor: pointer;
}

.copilot-crumbs__link:hover {
  text-decoration: underline;
}

.copilot-crumbs__text {
  color: var(--el-text-color-regular);
}

.copilot-msg__actions .el-button + .el-button,
.copilot-candidate .el-button + .el-button {
  margin-left: 0;
}

.copilot-candidates {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed var(--el-border-color-lighter);
}

.copilot-candidates__title {
  margin-bottom: 4px;
  color: var(--el-text-color-secondary);
  font-size: 11px;
}

.copilot-candidate {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  font-size: 12px;
}

.copilot-candidate__path {
  color: var(--el-text-color-secondary);
  font-size: 11px;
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

.copilot-file-input {
  display: none;
}

.copilot-image-preview {
  position: relative;
  margin-bottom: 6px;
  width: fit-content;
}

.copilot-image-preview img {
  max-width: 180px;
  max-height: 120px;
  border-radius: 6px;
  border: 1px solid var(--el-border-color-lighter);
}

.copilot-image-preview__clear {
  position: absolute;
  top: -6px;
  right: -6px;
  border: 0;
  border-radius: 50%;
  background: var(--el-fill-color-dark);
  color: var(--el-text-color-regular);
  cursor: pointer;
  line-height: 1;
}

/* 无障碍：键盘焦点可见 + 读屏消息区语义 + 高对比度 */
.copilot-msg__actions :deep(button:focus-visible),
.copilot-crumbs__link:focus-visible,
.copilot-image-preview__clear:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

@media (prefers-contrast: more) {
  .copilot-msg__bubble {
    border: 1px solid var(--el-text-color-primary);
  }
  .copilot-crumbs__text,
  .copilot-sources__label {
    color: var(--el-text-color-primary);
  }
}
</style>
