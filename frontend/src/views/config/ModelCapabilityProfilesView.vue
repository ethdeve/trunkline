<template>
  <div class="capability-profiles">
    <div class="page-actions-row">
      <el-alert :closable="false" class="desc-alert" show-icon type="info">
        <template #title>{{ t('modelCapability.help.title') }}</template>
        <div class="desc-list">
          <div>{{ t('modelCapability.help.body') }}</div>
          <div class="desc-source">{{ t('modelCapability.help.sourceNote') }}</div>
        </div>
      </el-alert>
    </div>

    <el-form :inline="true" class="filter-form" @submit.prevent>
      <el-form-item :label="t('modelCapability.filter.useCase')">
        <el-select v-model="filter.useCase" clearable :placeholder="t('modelCapability.filter.any')" style="width:150px">
          <el-option v-for="u in facets.useCases" :key="u" :label="u" :value="u" />
        </el-select>
      </el-form-item>
      <el-form-item :label="t('modelCapability.filter.vendor')">
        <el-select v-model="filter.vendor" clearable :placeholder="t('modelCapability.filter.any')" style="width:140px">
          <el-option v-for="v in facets.vendors" :key="v" :label="v" :value="v" />
        </el-select>
      </el-form-item>
      <el-form-item :label="t('modelCapability.filter.serviceType')">
        <el-select v-model="filter.serviceType" clearable :placeholder="t('modelCapability.filter.any')" style="width:130px">
          <el-option v-for="s in serviceTypes" :key="s" :label="s" :value="s" />
        </el-select>
      </el-form-item>
      <el-form-item :label="t('modelCapability.filter.preferStrength')">
        <el-select v-model="filter.preferStrength" clearable :placeholder="t('modelCapability.filter.any')" style="width:140px">
          <el-option v-for="s in strengthDims" :key="s.value" :label="s.label" :value="s.value" />
        </el-select>
      </el-form-item>
      <el-form-item :label="t('modelCapability.filter.maxLatency')">
        <el-select v-model="filter.minLatency" clearable :placeholder="t('modelCapability.filter.any')" style="width:130px">
          <el-option :label="t('modelCapability.level.low')" value="low" />
          <el-option :label="t('modelCapability.level.mid')" value="mid" />
          <el-option :label="t('modelCapability.level.high')" value="high" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" @click="loadList">{{ t('modelCapability.filter.apply') }}</el-button>
        <el-button @click="resetFilter">{{ t('modelCapability.filter.reset') }}</el-button>
        <el-button :loading="refreshing" @click="reloadProfiles">重新载入画像</el-button>
        <el-button v-if="canGenerate" type="success" plain @click="openGenerate">
          {{ t('assistant.profile.title') }}
        </el-button>
      </el-form-item>
    </el-form>

    <el-table ref="tableRef" v-loading="loading" :data="profiles" border fit class="cap-table" :max-height="tableMaxHeight">
      <el-table-column :label="t('modelCapability.col.model')" min-width="180">
        <template #default="scope">
          <div class="model-cell">
            <span class="model-name">{{ scope.row.modelId }}</span>
            <span v-if="scope.row.canonicalId && scope.row.canonicalId !== scope.row.modelId" class="model-canonical">
              → {{ scope.row.canonicalId }}
            </span>
          </div>
        </template>
      </el-table-column>
      <el-table-column :label="t('modelCapability.col.vendor')" prop="vendor" width="110" />
      <el-table-column :label="t('modelCapability.col.serviceType')" prop="serviceType" width="100" align="center" />
      <el-table-column :label="t('modelCapability.col.strengths')" min-width="220">
        <template #default="scope">
          <div class="strength-tags">
            <el-tooltip v-for="dim in strengthDims" :key="dim.value"
              :content="dim.label + ': ' + levelText(scope.row.strengths?.[dim.value])" placement="top">
              <el-tag :type="levelTagType(scope.row.strengths?.[dim.value])" class="strength-tag" size="small">
                {{ dim.short }}={{ levelShort(scope.row.strengths?.[dim.value]) }}
              </el-tag>
            </el-tooltip>
          </div>
        </template>
      </el-table-column>
      <el-table-column :label="t('modelCapability.col.functionCall')" width="100" align="center">
        <template #default="scope">
          <el-tag :type="boolTagType(scope.row.functionCall)" size="small">{{ boolText(scope.row.functionCall) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('modelCapability.col.contextWindow')" width="120" align="center">
        <template #default="scope">
          <span>{{ scope.row.contextWindow && scope.row.contextWindow !== 'unknown' ? formatWindow(scope.row.contextWindow) : '-' }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('modelCapability.col.multimodal')" width="100" align="center">
        <template #default="scope">
          <el-tag :type="boolTagType(scope.row.multimodal)" size="small">{{ boolText(scope.row.multimodal) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('modelCapability.col.cost')" width="90" align="center">
        <template #default="scope"><span>{{ levelShort(scope.row.cost) }}</span></template>
      </el-table-column>
      <el-table-column :label="t('modelCapability.col.latency')" width="90" align="center">
        <template #default="scope"><span>{{ levelShort(scope.row.latency) }}</span></template>
      </el-table-column>
      <el-table-column :label="t('modelCapability.col.useCases')" min-width="180">
        <template #default="scope">
          <el-tag v-for="u in scope.row.useCases" :key="u" class="usecase-tag" size="small" type="info">{{ u }}</el-tag>
          <span v-if="!scope.row.useCases?.length">-</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('modelCapability.col.source')" width="110" align="center">
        <template #default="scope">
          <el-tag :type="sourceTagType(scope.row.source)" size="small" :effect="scope.row.source === 'ai' ? 'dark' : 'light'">
            {{ scope.row.source === 'ai' ? 'AI 生成' : scope.row.source }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="版本" width="80" align="center">
        <template #default="scope">{{ scope.row.version ?? 0 }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90" align="center">
        <template #default="scope">
          <el-tag :type="scope.row.enabled === false ? 'danger' : 'success'" size="small">
            {{ scope.row.enabled === false ? '已删除' : '启用' }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>

    <div v-if="!loading && profiles.length === 0" class="profile-empty">
      <span>{{ t('assistant.profile.emptyHint') }}</span>
      <el-button v-if="canGenerate" type="success" plain size="small" @click="openGenerate">
        {{ t('assistant.profile.generate') }}
      </el-button>
    </div>

    <!-- T-A2：生成草稿的入口对话框（模型名 → 后端收集事实 → LLM 产草稿） -->
    <el-dialog
      v-model="generateVisible"
      :title="t('assistant.profile.title')"
      width="420px"
      :close-on-click-modal="false"
    >
      <el-form label-position="top" @submit.prevent>
        <el-form-item :label="t('assistant.profile.modelName')">
          <el-input
            v-model="modelName"
            :placeholder="t('assistant.profile.modelNamePlaceholder')"
            clearable
            @keyup.enter="doGenerate"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="generateVisible = false">{{ t('assistant.profile.cancel') }}</el-button>
        <el-button type="primary" :loading="generating" :disabled="!modelName.trim()" @click="doGenerate">
          {{ generating ? t('assistant.profile.generating') : t('assistant.profile.generate') }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 草稿预览卡：确认前不落库；编辑/冲突/失败均保留草稿 -->
    <ProfileDraftCard
      v-if="draft"
      :draft="draft"
      :current="currentForDraft"
      :saving="saving"
      :conflict="conflict"
      @confirm="confirmDraft"
      @cancel="draft = null"
      @view-latest="reloadProfiles"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { useTableMaxHeight } from '@/composables/useTableMaxHeight'
import {
  getCapabilityFacets,
  getCapabilityList,
  getAdminProfiles,
  refreshProfiles,
  type CapabilityFacets,
  type CapabilityFilter,
  type ModelCapabilityProfile
} from '@/api/modelCapabilities'
import { generateProfile, confirmProfile, type ProfileDraft } from '@/api/assistant'
import ProfileDraftCard from '@/components/ProfileDraftCard.vue'
import { useCopilot } from '@/composables/useCopilot'

const { t } = useI18n()

/* ---------- T-A2：AI 一键生成画像（草稿确认前不落库） ---------- */
const copilot = useCopilot()
const canGenerate = computed(() => copilot.enabled.value)
const generateVisible = ref(false)
const generating = ref(false)
const modelName = ref('')
const draft = ref<ProfileDraft | null>(null)
const saving = ref(false)
const conflict = ref(false)
const currentForDraft = computed(() =>
  profiles.value.find(p => p.canonicalId === draft.value?.canonicalId || p.modelId === draft.value?.modelId) || null
)

const openGenerate = () => {
  modelName.value = ''
  generateVisible.value = true
}

const doGenerate = async () => {
  const name = modelName.value.trim()
  if (!name || generating.value) return
  generating.value = true
  try {
    const res = await generateProfile(name)
    if (res.data?.success) {
      draft.value = res.data.data || null
      conflict.value = false
      generateVisible.value = false
    } else {
      ElMessage.error(res.data?.message || t('assistant.errors.unavailable'))
    }
  } catch {
    ElMessage.error(t('assistant.errors.unavailable'))
  } finally {
    generating.value = false
  }
}

/** 确认入库：source=ai 由服务端裁决；409/网络失败都保留草稿供修改重试。 */
const confirmDraft = async (value: ProfileDraft) => {
  saving.value = true
  try {
    const res = await confirmProfile(value)
    if (res.data?.success) {
      draft.value = null
      ElMessage.success(t('assistant.profile.saved'))
      await loadList()
    } else {
      ElMessage.warning(t('assistant.profile.failedKeep'))
    }
  } catch (error: unknown) {
    if ((error as { response?: { status?: number } })?.response?.status === 409) {
      conflict.value = true
    }
    ElMessage.warning(t('assistant.profile.failedKeep'))
  } finally {
    saving.value = false
  }
}

// 表格高度按视口剩余空间自适应：表格自身出滚动条（表头吸顶），
// 页面不被撑高 → 消除全局内容区的“外层垂直滚动条”。
// 画像页无分页器，底部只需预留内容区内边距（console-content padding-bottom 20px + 呼吸空间），
// 故传 32px 而非 composable 默认给分页器预留的 96px，让表格尽量占满视口高度。
const tableRef = ref()
const { maxHeight: tableMaxHeight } = useTableMaxHeight(tableRef, 32)

const loading = ref(false)
const refreshing = ref(false)
const profiles = ref<ModelCapabilityProfile[]>([])
const facets = ref<CapabilityFacets>({ vendors: [], useCases: [], provider: '' })
const serviceTypes = ['chat', 'embedding', 'rerank', 'tts', 'stt', 'imgGen', 'imgEdit']
const strengthDims = [
  { value: 'code', short: 'C', label: '代码' },
  { value: 'chinese', short: '中', label: '中文' },
  { value: 'math', short: 'M', label: '数学' },
  { value: 'reasoning', short: 'R', label: '推理' }
]
const filter = reactive<CapabilityFilter>({})

const reloadProfiles = async () => {
  refreshing.value = true
  try {
    const res = await refreshProfiles()
    if (res.data?.success) {
      ElMessage.success(`已重载 ${res.data.data?.count ?? 0} 条画像`)
      const list = await getAdminProfiles()
      if (list.data?.success) profiles.value = list.data.data || []
    } else {
      ElMessage.error(res.data?.message || '重新载入失败')
    }
  } finally {
    refreshing.value = false
  }
}

const loadList = async () => {
  loading.value = true
  try {
    const res = await getCapabilityList({ ...filter })
    if (res.data?.success) {
      profiles.value = res.data.data || []
    } else {
      ElMessage.error(res.data?.message || t('modelCapability.messages.fetchFailed'))
    }
  } catch {
    ElMessage.error(t('modelCapability.messages.fetchFailed'))
  } finally {
    loading.value = false
  }
}

const loadFacets = async () => {
  try {
    const res = await getCapabilityFacets()
    if (res.data?.success && res.data.data) {
      facets.value = res.data.data
    }
  } catch {
    // 筛选项失败不阻断主列表
  }
}

const resetFilter = () => {
  Object.keys(filter).forEach((key) => delete (filter as Record<string, unknown>)[key])
  loadList()
}

const levelShort = (v?: string) => {
  if (!v || v === 'unknown') return '-'
  return v === 'high' ? t('modelCapability.level.high').slice(0, 1)
    : v === 'mid' ? t('modelCapability.level.mid').slice(0, 1)
      : t('modelCapability.level.low').slice(0, 1)
}
const levelText = (v?: string) => {
  if (!v || v === 'unknown') return t('modelCapability.level.unknown')
  return t(`modelCapability.level.${v}`)
}
const levelTagType = (v?: string): 'success' | 'warning' | 'info' | 'danger' => {
  if (v === 'high') return 'success'
  if (v === 'mid') return 'warning'
  if (v === 'low') return 'info'
  return 'info'
}
const boolText = (v?: string) => {
  if (v === 'yes') return t('modelCapability.bool.yes')
  if (v === 'no') return t('modelCapability.bool.no')
  return t('modelCapability.bool.unknown')
}
const boolTagType = (v?: string): 'success' | 'info' | 'warning' => {
  if (v === 'yes') return 'success'
  if (v === 'no') return 'info'
  return 'warning'
}
const sourceTagType = (v?: string): 'success' | 'warning' | 'info' | 'primary' => {
  if (v === 'ai') return 'primary'
  if (v === 'persisted' || v === 'spi') return 'success'
  if (v === 'probe' || v === 'resolver') return 'warning'
  return 'info'
}
const formatWindow = (v: string) => {
  const n = Number(v)
  if (!Number.isFinite(n)) return v
  return n >= 1000 ? `${Math.round(n / 1000)}K` : v
}

onMounted(() => {
  loadFacets()
  loadList()
})
</script>

<style scoped>
/* 表格高度自适应视口：仅表格内部滚动，页面不撑高 → 无外层垂直滚动条 */
.capability-profiles { padding: 4px 0; }
.cap-table { width: 100%; }
.desc-alert { margin-bottom: 12px; }
.desc-list div { line-height: 1.7; }
.desc-source { color: var(--el-text-color-secondary); font-size: 12px; }
.filter-form { margin-bottom: 8px; }
.model-cell { display: flex; flex-direction: column; }
.model-name { font-weight: 500; }
.model-canonical { color: var(--el-text-color-secondary); font-size: 12px; }
.strength-tags { display: flex; gap: 4px; flex-wrap: wrap; }
.strength-tag, .usecase-tag { margin-right: 2px; }
.profile-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 24px 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
</style>
