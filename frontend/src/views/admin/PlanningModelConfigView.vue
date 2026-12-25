<template>
  <div>
    <a-card title="规划模型 API 配置与顺位路由" :loading="loading">
      <a-alert
        v-if="!canEdit"
        type="warning"
        show-icon
        style="margin-bottom: 16px"
        message="只读查看模式"
        description="当前角色仅具备查看规划模型配置与查询模型调用明细的权限；修改模型配置、API Key 或调整调用顺位仅系统管理员（SYSTEM_ADMIN）可操作。"
        data-testid="readonly-banner"
      />
      <a-alert
        v-if="!loading && hasNoConfiguredApiKey"
        type="error"
        show-icon
        style="margin-bottom: 16px"
        message="当前所有已启用规划模型均未配置有效 API Key"
        description="未配置可用 API Key 时，开放式任务将无法调用外部规划模型并自动降级至基线模板执行。请由系统管理员（admin）在下方列表点击对应模型的“编辑”填入 API Key 并保存应用，或在服务器 .env 中配置 DASHSCOPE_API_KEY / FALLBACK_MODEL_API_KEY 实现更新部署自动保留。"
        data-testid="no-api-key-banner"
      />
      <a-alert
        type="info"
        show-icon
        style="margin-bottom: 16px"
        message="多模型独立密钥与顺位故障切换说明"
        description="支持配置任意多个规划模型条目，每个模型均可独立设置 API 基础地址、模型名称与 API Key。系统默认按下方列表顺位从第 1 顺位起依次尝试调用，仅当模型不可用（未配密钥、超时、网络异常或 HTTP 非 200）时自动切换下一顺位；协议/内容不合规（1002）不切换。"
      />

      <a-card type="inner" title="当前生效状态与最近一次调用监控" style="margin-bottom: 16px">
        <a-descriptions bordered :column="{ xs: 1, sm: 2 }" size="small">
          <a-descriptions-item label="当前顺位策略" :span="2">
            <a-tag color="blue" data-testid="current-preferred-model">
              {{ currentPreferredModelText }}
            </a-tag>
          </a-descriptions-item>
          <a-descriptions-item label="最近一次实际命中模型">
            <template v-if="config.lastUsedSlot && config.lastUsedSlot !== 'NONE'">
              <a-tag :color="providerColor(config.lastUsedSlot)" data-testid="last-used-model">
                {{ providerLabel(config.lastUsedSlot) }}：{{ config.lastUsedModel || '—' }}
              </a-tag>
            </template>
            <template v-else>
              <a-tag data-testid="last-used-model">尚无调用记录</a-tag>
            </template>
          </a-descriptions-item>
          <a-descriptions-item label="最近一次调用时间">
            <span data-testid="last-call-at">{{ config.lastCallAt || '—' }}</span>
          </a-descriptions-item>
          <a-descriptions-item label="最近一次调用结果详情" :span="2">
            <span data-testid="last-call-status">{{ config.lastCallStatus || '尚未发生模型调用' }}</span>
          </a-descriptions-item>
        </a-descriptions>
      </a-card>

      <a-card type="inner" title="规划模型优先级列表（由高到低）" style="margin-bottom: 16px">
        <template #extra>
          <a-space>
            <a-button v-if="canEdit" type="dashed" @click="openAddModal" data-testid="add-model-btn">
              + 新增模型
            </a-button>
            <a-button @click="loadConfig" :disabled="saving">刷新状态</a-button>
          </a-space>
        </template>

        <a-table
          :dataSource="form.models"
          :columns="modelColumns"
          :pagination="false"
          rowKey="id"
          size="small"
          data-testid="models-table"
        >
          <template #bodyCell="{ column, record, index }">
            <template v-if="column.key === 'priority'">
              <a-tag :color="index === 0 ? 'green' : 'blue'">第 {{ index + 1 }} 顺位</a-tag>
            </template>
            <template v-else-if="column.key === 'displayName'">
              <b>{{ record.displayName || record.model }}</b>
            </template>
            <template v-else-if="column.dataIndex === 'model'">
              <code>{{ record.model }}</code>
            </template>
            <template v-else-if="column.dataIndex === 'baseUrl'">
              <span style="word-break: break-all">{{ record.baseUrl }}</span>
            </template>
            <template v-else-if="column.key === 'apiKey'">
              <a-tag v-if="record.clearApiKey" color="orange">待保存清除</a-tag>
              <a-tag v-else-if="record.apiKey" color="cyan">待保存新密钥</a-tag>
              <a-tag v-else-if="record.apiKeyConfigured" color="green">
                已配置（{{ record.apiKeyMasked }}）
              </a-tag>
              <a-tag v-else color="default">未配置</a-tag>
            </template>
            <template v-else-if="column.key === 'enabled'">
              <a-switch
                v-if="canEdit"
                v-model:checked="record.enabled"
                checked-children="启用"
                un-checked-children="停用"
                size="small"
              />
              <a-tag v-else :color="record.enabled ? 'green' : 'default'">
                {{ record.enabled ? '已启用' : '已停用' }}
              </a-tag>
            </template>
            <template v-else-if="column.key === 'actions'">
              <a-space size="small">
                <a-button size="small" :disabled="index === 0" @click="moveModel(index, -1)">上移</a-button>
                <a-button size="small" :disabled="index === form.models.length - 1" @click="moveModel(index, 1)">下移</a-button>
                <a-button size="small" type="link" @click="openEditModal(record, index)">编辑</a-button>
                <a-popconfirm
                  title="确定删除该模型条目吗？（点击下方“保存配置并应用”后生效）"
                  ok-text="删除"
                  cancel-text="取消"
                  :disabled="form.models.length <= 1"
                  @confirm="removeModel(index)"
                >
                  <a-button size="small" type="link" danger :disabled="form.models.length <= 1">删除</a-button>
                </a-popconfirm>
              </a-space>
            </template>
          </template>
        </a-table>

        <div v-if="canEdit" style="margin-top: 16px">
          <a-button type="primary" :loading="saving" @click="handleSave" data-testid="save-model-config">
            保存配置并应用
          </a-button>
          <span style="margin-left: 12px; color: #8c8c8c; font-size: 12px">
            调整顺位、增删模型或修改密钥后，点击“保存配置并应用”即刻热生效。
          </span>
        </div>
      </a-card>
    </a-card>

    <a-modal
      v-model:open="editModalVisible"
      :title="editingIndex === -1 ? '新增规划模型' : '编辑规划模型'"
      ok-text="确定"
      cancel-text="取消"
      @ok="handleConfirmEdit"
    >
      <a-form layout="vertical" :model="editingForm">
        <a-form-item label="显示名称（备注）">
          <a-input
            v-model:value="editingForm.displayName"
            placeholder="例如：千问 Qwen4-Max（留空默认取模型名称）"
          />
        </a-form-item>
        <a-form-item label="模型名称（请求体 model 参数）" required>
          <a-input
            v-model:value="editingForm.model"
            placeholder="例如：qwen4-max、kimi-k3.1-pro、deepseek-v4.1-flash、gpt-6.1-sol"
            data-testid="modal-model-name"
          />
        </a-form-item>
        <a-form-item label="API 基础地址（HTTPS）" required>
          <a-input
            v-model:value="editingForm.baseUrl"
            placeholder="https://maas.qianwenaiapi.com/compatible-mode/v1"
            data-testid="modal-base-url"
          />
        </a-form-item>
        <a-form-item
          label="独立 API Key"
          :extra="editingForm.apiKeyConfigured ? `当前已保存：${editingForm.apiKeyMasked}；留空表示保持现有密钥不变，输入新密钥将覆盖保存` : '请输入该模型对应的 API Key'"
        >
          <a-input-password
            v-model:value="editingForm.apiKey"
            placeholder="输入新的 API Key（留空保持不变）"
            autocomplete="new-password"
            data-testid="modal-api-key"
          />
        </a-form-item>
        <a-form-item v-if="editingForm.apiKeyConfigured">
          <a-checkbox v-model:checked="editingForm.clearApiKey">
            清除该模型已保存的 API Key
          </a-checkbox>
        </a-form-item>
        <a-form-item label="启用状态">
          <a-switch v-model:checked="editingForm.enabled" checked-children="启用" un-checked-children="停用" />
        </a-form-item>
      </a-form>
    </a-modal>

    <a-card title="规划模型历史调用明细" style="margin-top: 16px" data-testid="planning-model-call-logs-card">
      <a-space style="margin-bottom: 16px" wrap>
        <a-input
          v-model:value="logFilters.taskCode"
          placeholder="任务编号（模糊搜索）"
          allow-clear
          style="width: 190px"
          @pressEnter="handleSearchLogs"
        />
        <a-select
          v-model:value="logFilters.callType"
          placeholder="调用类型"
          allow-clear
          style="width: 140px"
        >
          <a-select-option value="GOAL_UNDERSTANDING">目标理解</a-select-option>
          <a-select-option value="PLAN_GENERATION">计划生成</a-select-option>
          <a-select-option value="REPLANNING">局部重规划</a-select-option>
        </a-select>
        <a-select
          v-model:value="logFilters.provider"
          placeholder="命中顺位/通道"
          allow-clear
          style="width: 140px"
        >
          <a-select-option value="PRIORITY_1">第1顺位</a-select-option>
          <a-select-option value="PRIORITY_2">第2顺位</a-select-option>
          <a-select-option value="PRIORITY_3">第3顺位</a-select-option>
          <a-select-option value="PRIORITY_4">第4顺位</a-select-option>
          <a-select-option value="PRIORITY_5">第5顺位</a-select-option>
          <a-select-option value="PRIMARY">第一模型（历史）</a-select-option>
          <a-select-option value="SECONDARY">第二模型（历史）</a-select-option>
          <a-select-option value="EXTERNAL">外部端点</a-select-option>
        </a-select>
        <a-input
          v-model:value="logFilters.modelName"
          placeholder="模型名称"
          allow-clear
          style="width: 160px"
          @pressEnter="handleSearchLogs"
        />
        <a-select
          v-model:value="logFilters.status"
          placeholder="调用状态"
          allow-clear
          style="width: 120px"
        >
          <a-select-option value="SUCCESS">成功</a-select-option>
          <a-select-option value="FAILED">失败</a-select-option>
        </a-select>
        <a-range-picker
          v-model:value="logTimeRange"
          format="YYYY-MM-DD"
        />
        <a-button type="primary" :loading="logsLoading" @click="handleSearchLogs">查询</a-button>
        <a-button @click="handleResetLogs">重置</a-button>
      </a-space>

      <a-table
        :dataSource="callLogs"
        :columns="logColumns"
        :loading="logsLoading"
        :pagination="logPagination"
        rowKey="id"
        size="small"
        @change="handleLogTableChange"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.dataIndex === 'createdAt'">
            {{ formatLogTime(record.createdAt) }}
          </template>
          <template v-else-if="column.dataIndex === 'taskCode'">
            <router-link v-if="record.taskId && record.taskCode && canViewTaskDetail" :to="`/tasks/${record.taskId}`">
              {{ record.taskCode }}
            </router-link>
            <span v-else>{{ record.taskCode || '—' }}</span>
          </template>
          <template v-else-if="column.dataIndex === 'callType'">
            <a-tag :color="callTypeColor(record.callType)">{{ callTypeLabel(record.callType) }}</a-tag>
          </template>
          <template v-else-if="column.dataIndex === 'modelName'">
            <a-tag :color="providerColor(record.provider)">{{ providerLabel(record.provider) }}</a-tag>
            <span>{{ record.modelName || '—' }}</span>
          </template>
          <template v-else-if="column.dataIndex === 'status'">
            <a-tag :color="record.status === 'SUCCESS' ? 'green' : 'red'">
              {{ record.status === 'SUCCESS' ? '成功' : '失败' }}
            </a-tag>
          </template>
          <template v-else-if="column.dataIndex === 'elapsedMs'">
            {{ record.elapsedMs != null ? `${record.elapsedMs} ms` : '—' }}
          </template>
          <template v-else-if="column.key === 'tokens'">
            <span v-if="record.inputTokens != null || record.outputTokens != null">
              {{ record.inputTokens ?? 0 }} / {{ record.outputTokens ?? 0 }} / <b>{{ record.totalTokens ?? ((record.inputTokens || 0) + (record.outputTokens || 0)) }}</b>
            </span>
            <span v-else>—</span>
          </template>
          <template v-else-if="column.key === 'summary'">
            <span v-if="record.status !== 'SUCCESS' && record.errorMessage" style="color: #cf1322">
              {{ truncateText(record.errorMessage, 60) }}
            </span>
            <span v-else-if="record.planRationale">
              {{ truncateText(record.planRationale, 60) }}
            </span>
            <span v-else style="color: #8c8c8c">—</span>
          </template>
          <template v-else-if="column.key === 'action'">
            <a @click="openLogDetail(record)" data-testid="view-model-call-detail">查看明细</a>
          </template>
        </template>
      </a-table>
    </a-card>

    <a-modal
      v-model:open="detailModalVisible"
      title="规划模型调用完整输入输出明细"
      width="960px"
      :footer="null"
    >
      <ModelCallDetailView v-if="selectedCallLog" :record="selectedCallLog" />
    </a-modal>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import dayjs from 'dayjs'
import { message } from 'ant-design-vue'
import request from '../../api/request'
import { useAuthStore } from '../../store/auth'
import ModelCallDetailView from '../../components/ModelCallDetailView.vue'

const authStore = useAuthStore()
const canEdit = computed(() => authStore.role === 'SYSTEM_ADMIN')
const hasNoConfiguredApiKey = computed(() => {
  const enabledModels = (form.models || []).filter((m) => m.enabled !== false)
  if (!enabledModels.length) return true
  return enabledModels.every((m) => !m.apiKeyConfigured && !String(m.apiKey || '').trim())
})
const canViewTaskDetail = computed(() => authStore.role === 'OPERATOR' || authStore.role === 'SYSTEM_ADMIN')

const loading = ref(false)
const saving = ref(false)

const config = reactive({
  activeMode: 'AUTO_FAILOVER',
  activeModelId: '',
  fallbackEnabled: true,
  models: [],
  lastUsedSlot: 'NONE',
  lastUsedModel: '',
  lastCallStatus: '尚未发生模型调用',
  lastCallAt: ''
})

const form = reactive({
  activeMode: 'AUTO_FAILOVER',
  activeModelId: '',
  models: []
})

const modelColumns = computed(() => {
  const cols = [
    { title: '顺位', key: 'priority', width: 95 },
    { title: '显示名称', key: 'displayName', width: 190 },
    { title: '模型名称（model）', dataIndex: 'model', width: 185 },
    { title: 'API 基础地址', dataIndex: 'baseUrl' },
    { title: 'API Key 状态', key: 'apiKey', width: 175 },
    { title: '状态', key: 'enabled', width: 90 }
  ]
  if (canEdit.value) {
    cols.push({ title: '操作', key: 'actions', width: 220 })
  }
  return cols
})

const currentPreferredModelText = computed(() => {
  const list = Array.isArray(config.models) ? config.models : []
  if (list.length === 0) return '未配置模型'
  const enabledNames = list.filter((m) => m.enabled).map((m) => m.model)
  if (enabledNames.length === 0) return '当前无已启用模型'
  return enabledNames.join(' → ')
})

function applyView(data) {
  if (!data) return
  config.models = Array.isArray(data.models) ? data.models : []
  config.lastUsedSlot = data.lastUsedSlot || 'NONE'
  config.lastUsedModel = data.lastUsedModel || ''
  config.lastCallStatus = data.lastCallStatus || '尚未发生模型调用'
  config.lastCallAt = data.lastCallAt || ''

  form.models = config.models.map((m) => ({
    id: m.id,
    displayName: m.displayName || m.model,
    baseUrl: m.baseUrl || '',
    model: m.model || '',
    enabled: m.enabled !== false,
    apiKeyConfigured: Boolean(m.apiKeyConfigured),
    apiKeyMasked: m.apiKeyMasked || '',
    apiKey: '',
    clearApiKey: false
  }))
}

async function loadConfig() {
  loading.value = true
  try {
    const res = await request.get('/system-settings/planning-models')
    applyView(res.data)
  } finally {
    loading.value = false
  }
}

const editModalVisible = ref(false)
const editingIndex = ref(-1)
const editingForm = reactive({
  id: '',
  displayName: '',
  model: '',
  baseUrl: 'https://maas.qianwenaiapi.com/compatible-mode/v1',
  apiKey: '',
  clearApiKey: false,
  apiKeyConfigured: false,
  apiKeyMasked: '',
  enabled: true
})

function openAddModal() {
  editingIndex.value = -1
  editingForm.id = `model-${Date.now().toString(36)}`
  editingForm.displayName = ''
  editingForm.model = ''
  editingForm.baseUrl = 'https://maas.qianwenaiapi.com/compatible-mode/v1'
  editingForm.apiKey = ''
  editingForm.clearApiKey = false
  editingForm.apiKeyConfigured = false
  editingForm.apiKeyMasked = ''
  editingForm.enabled = true
  editModalVisible.value = true
}

function openEditModal(record, index) {
  editingIndex.value = index
  editingForm.id = record.id
  editingForm.displayName = record.displayName || record.model
  editingForm.model = record.model
  editingForm.baseUrl = record.baseUrl
  editingForm.apiKey = record.apiKey || ''
  editingForm.clearApiKey = Boolean(record.clearApiKey)
  editingForm.apiKeyConfigured = Boolean(record.apiKeyConfigured)
  editingForm.apiKeyMasked = record.apiKeyMasked || ''
  editingForm.enabled = record.enabled !== false
  editModalVisible.value = true
}

function handleConfirmEdit() {
  const model = (editingForm.model || '').trim()
  const baseUrl = (editingForm.baseUrl || '').trim()
  if (!model) {
    message.warning('请输入模型名称')
    return
  }
  if (!baseUrl || !baseUrl.startsWith('https://')) {
    message.warning('API 基础地址必须以 https:// 开头')
    return
  }
  const item = {
    id: editingForm.id,
    displayName: (editingForm.displayName || '').trim() || model,
    model,
    baseUrl,
    apiKey: (editingForm.apiKey || '').trim(),
    clearApiKey: Boolean(editingForm.clearApiKey),
    apiKeyConfigured: editingForm.apiKeyConfigured,
    apiKeyMasked: editingForm.apiKeyMasked,
    enabled: Boolean(editingForm.enabled)
  }
  if (editingIndex.value === -1) {
    form.models.push(item)
    if (!form.activeModelId) {
      form.activeModelId = item.id
    }
  } else {
    form.models.splice(editingIndex.value, 1, item)
  }
  editModalVisible.value = false
}

function moveModel(index, delta) {
  const target = index + delta
  if (target < 0 || target >= form.models.length) return
  const arr = [...form.models]
  const [moved] = arr.splice(index, 1)
  arr.splice(target, 0, moved)
  form.models = arr
}

function removeModel(index) {
  if (form.models.length <= 1) return
  const [removed] = form.models.splice(index, 1)
  if (removed && form.activeModelId === removed.id) {
    form.activeModelId = form.models[0]?.id || ''
  }
}

async function handleSave() {
  if (!canEdit.value || saving.value) return
  if (form.models.length === 0) {
    message.warning('至少需要保留一个规划模型')
    return
  }
  saving.value = true
  try {
    const payload = {
      activeMode: 'AUTO_FAILOVER',
      models: form.models.map((m) => ({
        id: m.id,
        displayName: m.displayName,
        baseUrl: m.baseUrl,
        model: m.model,
        apiKey: m.apiKey,
        clearApiKey: m.clearApiKey,
        enabled: m.enabled
      }))
    }
    const res = await request.put('/system-settings/planning-models', payload)
    applyView(res.data)
    message.success('规划模型配置及调用顺位已保存并生效')
  } finally {
    saving.value = false
  }
}

const logsLoading = ref(false)
const callLogs = ref([])
const logTimeRange = ref([dayjs().subtract(6, 'day').startOf('day'), dayjs().endOf('day')])
const logFilters = reactive({
  taskCode: '',
  callType: undefined,
  provider: undefined,
  modelName: '',
  status: undefined
})
const logPagination = reactive({
  current: 1,
  pageSize: 20,
  total: 0,
  showSizeChanger: true,
  showTotal: (total) => `共 ${total} 条调用记录`
})
const detailModalVisible = ref(false)
const selectedCallLog = ref(null)

const logColumns = [
  { title: '调用时间', dataIndex: 'createdAt', width: 165 },
  { title: '任务编号', dataIndex: 'taskCode', width: 170 },
  { title: '调用类型', dataIndex: 'callType', width: 105 },
  { title: '顺位 / 模型', dataIndex: 'modelName', width: 220 },
  { title: '状态', dataIndex: 'status', width: 80 },
  { title: '耗时', dataIndex: 'elapsedMs', width: 90 },
  { title: 'Token（入/出/总）', key: 'tokens', width: 145 },
  { title: '规划理由 / 错误摘要', key: 'summary', ellipsis: true },
  { title: '操作', key: 'action', width: 85 }
]

function callTypeLabel(type) {
  if (type === 'GOAL_UNDERSTANDING') return '目标理解'
  if (type === 'PLAN_GENERATION') return '计划生成'
  if (type === 'REPLANNING') return '局部重规划'
  return type || '未知'
}

function callTypeColor(type) {
  if (type === 'GOAL_UNDERSTANDING') return 'blue'
  if (type === 'PLAN_GENERATION') return 'geekblue'
  if (type === 'REPLANNING') return 'orange'
  return 'default'
}

function providerLabel(provider) {
  if (!provider) return '—'
  if (provider.startsWith('PRIORITY_')) return `第${provider.slice('PRIORITY_'.length)}顺位`
  if (provider === 'PRIMARY') return '第一模型'
  if (provider === 'SECONDARY') return '第二模型'
  if (provider === 'EXTERNAL') return '外部端点'
  return provider
}

function providerColor(provider) {
  if (provider === 'PRIORITY_1' || provider === 'PRIMARY') return 'cyan'
  if (provider && provider.startsWith('PRIORITY_')) return 'blue'
  if (provider === 'SECONDARY') return 'purple'
  return 'default'
}

function formatLogTime(val) {
  if (!val) return '—'
  return String(val).replace('T', ' ').slice(0, 19)
}

function truncateText(text, max) {
  if (!text) return ''
  return text.length > max ? text.slice(0, max) + '…' : text
}

async function fetchCallLogs() {
  logsLoading.value = true
  try {
    const params = {
      page: logPagination.current,
      size: logPagination.pageSize
    }
    if (logFilters.taskCode?.trim()) params.taskCode = logFilters.taskCode.trim()
    if (logFilters.callType) params.callType = logFilters.callType
    if (logFilters.provider) params.provider = logFilters.provider
    if (logFilters.modelName?.trim()) params.modelName = logFilters.modelName.trim()
    if (logFilters.status) params.status = logFilters.status
    if (Array.isArray(logTimeRange.value) && logTimeRange.value.length === 2) {
      params.startTime = logTimeRange.value[0].startOf('day').format('YYYY-MM-DDTHH:mm:ss')
      params.endTime = logTimeRange.value[1].endOf('day').format('YYYY-MM-DDTHH:mm:ss')
    }
    const res = await request.get('/system-settings/planning-models/call-logs', { params })
    callLogs.value = res.data?.content || []
    logPagination.total = res.data?.totalElements ?? 0
  } finally {
    logsLoading.value = false
  }
}

function handleSearchLogs() {
  logPagination.current = 1
  fetchCallLogs()
}

function handleResetLogs() {
  logFilters.taskCode = ''
  logFilters.callType = undefined
  logFilters.provider = undefined
  logFilters.modelName = ''
  logFilters.status = undefined
  logTimeRange.value = [dayjs().subtract(6, 'day').startOf('day'), dayjs().endOf('day')]
  logPagination.current = 1
  fetchCallLogs()
}

function handleLogTableChange(pag) {
  logPagination.current = pag.current
  logPagination.pageSize = pag.pageSize
  fetchCallLogs()
}

function openLogDetail(record) {
  selectedCallLog.value = record
  detailModalVisible.value = true
}

onMounted(() => {
  loadConfig()
  fetchCallLogs()
})
</script>
