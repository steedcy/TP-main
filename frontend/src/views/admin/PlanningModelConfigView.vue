<template>
  <div>
    <a-card title="规划模型 API 配置与手动切换" :loading="loading">
      <a-alert
        type="info"
        show-icon
        style="margin-bottom: 16px"
        message="主备任务规划模型路由与切换说明"
        description="支持「主备自动切换」「强制仅用第一模型」「强制仅用第二模型」三种模式。默认配置为「强制仅使用第二模型（gpt-6.1-sol）」。自动切换模式下默认使用第一模型（Kimi），仅当第一模型不可用（密钥未配置、连接超时、网络异常或 HTTP 非 200）时自动切换调用第二模型（gpt-6.1-sol）；内容不合规（1002）不切换。也可在下方手动指定当前使用的模型，保存后立即生效。"
      />

      <a-card type="inner" title="当前生效状态与最近一次调用监控" style="margin-bottom: 16px">
        <a-descriptions bordered :column="{ xs: 1, sm: 2 }" size="small">
          <a-descriptions-item label="当前生效调用模式">
            <a-tag :color="activeModeColor" data-testid="current-active-mode">
              {{ activeModeLabel }}
            </a-tag>
          </a-descriptions-item>
          <a-descriptions-item label="当前首选调用模型">
            <a-tag color="blue" data-testid="current-preferred-model">
              {{ currentPreferredModelText }}
            </a-tag>
          </a-descriptions-item>
          <a-descriptions-item label="最近一次实际命中模型">
            <template v-if="config.lastUsedSlot === 'PRIMARY'">
              <a-tag color="cyan" data-testid="last-used-model">第一模型：{{ config.lastUsedModel }}</a-tag>
            </template>
            <template v-else-if="config.lastUsedSlot === 'SECONDARY'">
              <a-tag color="purple" data-testid="last-used-model">第二模型：{{ config.lastUsedModel }}</a-tag>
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

      <a-form :model="form" layout="vertical" @finish="handleSave">
        <a-card type="inner" title="手动切换调用模式" style="margin-bottom: 16px">
          <a-form-item label="选择当前规划模型调用模式" name="activeMode" style="margin-bottom: 0">
            <a-radio-group v-model:value="form.activeMode" button-style="solid" data-testid="active-mode-group">
              <a-radio-button value="AUTO_FAILOVER">
                主备自动切换（推荐：优先第一模型 Kimi，不可用时自动切第二模型）
              </a-radio-button>
              <a-radio-button value="PRIMARY_ONLY">
                仅使用第一模型（强制 Kimi）
              </a-radio-button>
              <a-radio-button value="SECONDARY_ONLY">
                仅使用第二模型（强制直连 gpt-6.1-sol）
              </a-radio-button>
            </a-radio-group>
          </a-form-item>
        </a-card>

        <a-row :gutter="24">
          <a-col :xs="24" :lg="12">
            <a-card type="inner" title="第一模型（主模型：Kimi / Moonshot）">
              <a-descriptions bordered :column="1" size="small" style="margin-bottom: 16px">
                <a-descriptions-item label="当前密钥状态">
                  <a-tag :color="config.moonshotKeyConfigured ? 'green' : 'default'" data-testid="moonshot-key-status">
                    {{ config.moonshotKeyConfigured ? `已配置（${config.moonshotApiKeyMasked}）` : '未配置' }}
                  </a-tag>
                </a-descriptions-item>
              </a-descriptions>

              <a-form-item label="API 基础地址（HTTPS）" name="moonshotBaseUrl">
                <a-input
                  v-model:value="form.moonshotBaseUrl"
                  placeholder="https://api.moonshot.cn/v1"
                  data-testid="moonshot-base-url"
                />
              </a-form-item>

              <a-form-item label="模型名称" name="moonshotModel">
                <a-input
                  v-model:value="form.moonshotModel"
                  placeholder="kimi-k2.6"
                  data-testid="moonshot-model"
                />
              </a-form-item>

              <a-form-item
                label="API Key"
                name="moonshotApiKey"
                :extra="config.moonshotKeyConfigured ? '留空表示保持现有密钥不变；输入新密钥将覆盖保存' : '请输入 Kimi API Key'"
              >
                <a-input-password
                  v-model:value="form.moonshotApiKey"
                  placeholder="输入新的 Kimi API Key（留空保持不变）"
                  autocomplete="new-password"
                  data-testid="moonshot-api-key"
                />
              </a-form-item>

              <a-form-item v-if="config.moonshotKeyConfigured" name="clearMoonshotApiKey">
                <a-checkbox v-model:checked="form.clearMoonshotApiKey">
                  清除已保存的第一模型 API Key
                </a-checkbox>
              </a-form-item>
            </a-card>
          </a-col>

          <a-col :xs="24" :lg="12">
            <a-card type="inner" title="第二模型（默认主力模型：gpt-6.1-sol / OpenAI 兼容中转）">
              <a-descriptions bordered :column="1" size="small" style="margin-bottom: 16px">
                <a-descriptions-item label="当前密钥状态">
                  <a-tag :color="config.claudeKeyConfigured ? 'green' : 'default'" data-testid="claude-key-status">
                    {{ config.claudeKeyConfigured ? `已配置（${config.claudeApiKeyMasked}）` : '未配置' }}
                  </a-tag>
                </a-descriptions-item>
              </a-descriptions>

              <a-form-item label="API 基础地址（HTTPS）" name="claudeBaseUrl">
                <a-input
                  v-model:value="form.claudeBaseUrl"
                  placeholder="https://ai.axuremart.com/v1"
                  data-testid="claude-base-url"
                />
              </a-form-item>

              <a-form-item label="模型名称" name="claudeModel">
                <a-input
                  v-model:value="form.claudeModel"
                  placeholder="gpt-6.1-sol"
                  data-testid="claude-model"
                />
              </a-form-item>

              <a-form-item
                label="API Key"
                name="claudeApiKey"
                :extra="config.claudeKeyConfigured ? '留空表示保持现有密钥不变；输入新密钥将覆盖保存' : '请输入第二模型 API Key'"
              >
                <a-input-password
                  v-model:value="form.claudeApiKey"
                  placeholder="输入新的第二模型 API Key（留空保持不变）"
                  autocomplete="new-password"
                  data-testid="claude-api-key"
                />
              </a-form-item>

              <a-form-item v-if="config.claudeKeyConfigured" name="clearClaudeApiKey">
                <a-checkbox v-model:checked="form.clearClaudeApiKey">
                  清除已保存的第二模型 API Key
                </a-checkbox>
              </a-form-item>
            </a-card>
          </a-col>
        </a-row>

        <div style="margin-top: 16px">
          <a-button type="primary" :loading="saving" @click="handleSave" data-testid="save-model-config">
            保存配置并应用模式
          </a-button>
          <a-button style="margin-left: 8px" @click="loadConfig" :disabled="saving">
            刷新状态
          </a-button>
        </div>
      </a-form>
    </a-card>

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
          @change="handleSearchLogs"
        >
          <a-select-option value="GOAL_UNDERSTANDING">目标理解</a-select-option>
          <a-select-option value="PLAN_GENERATION">计划生成</a-select-option>
          <a-select-option value="REPLANNING">局部重规划</a-select-option>
        </a-select>
        <a-select
          v-model:value="logFilters.provider"
          placeholder="命中通道"
          allow-clear
          style="width: 130px"
          @change="handleSearchLogs"
        >
          <a-select-option value="PRIMARY">第一模型</a-select-option>
          <a-select-option value="SECONDARY">第二模型</a-select-option>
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
          @change="handleSearchLogs"
        >
          <a-select-option value="SUCCESS">成功</a-select-option>
          <a-select-option value="FAILED">失败</a-select-option>
        </a-select>
        <a-range-picker
          v-model:value="logTimeRange"
          format="YYYY-MM-DD"
          @change="handleSearchLogs"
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
            <router-link v-if="record.taskId && record.taskCode" :to="`/tasks/${record.taskId}`">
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
import ModelCallDetailView from '../../components/ModelCallDetailView.vue'

const loading = ref(false)
const saving = ref(false)

const config = reactive({
  moonshotBaseUrl: 'https://api.moonshot.cn/v1',
  moonshotModel: 'kimi-k2.6',
  moonshotKeyConfigured: false,
  moonshotApiKeyMasked: '',
  fallbackEnabled: false,
  activeMode: 'SECONDARY_ONLY',
  claudeBaseUrl: 'https://ai.axuremart.com/v1',
  claudeModel: 'gpt-6.1-sol',
  claudeKeyConfigured: false,
  claudeApiKeyMasked: '',
  lastUsedSlot: 'NONE',
  lastUsedModel: '',
  lastCallStatus: '尚未发生模型调用',
  lastCallAt: ''
})

const form = reactive({
  moonshotBaseUrl: 'https://api.moonshot.cn/v1',
  moonshotModel: 'kimi-k2.6',
  moonshotApiKey: '',
  clearMoonshotApiKey: false,
  activeMode: 'SECONDARY_ONLY',
  claudeBaseUrl: 'https://ai.axuremart.com/v1',
  claudeModel: 'gpt-6.1-sol',
  claudeApiKey: '',
  clearClaudeApiKey: false
})

const activeModeLabel = computed(() => {
  if (config.activeMode === 'SECONDARY_ONLY') return '强制仅使用第二模型'
  if (config.activeMode === 'AUTO_FAILOVER') return '主备自动切换（第一模型优先 -> 第二模型兜底）'
  return '仅使用第一模型'
})

const activeModeColor = computed(() => {
  if (config.activeMode === 'SECONDARY_ONLY') return 'purple'
  if (config.activeMode === 'AUTO_FAILOVER') return 'green'
  return 'blue'
})

const currentPreferredModelText = computed(() => {
  if (config.activeMode === 'SECONDARY_ONLY') {
    return `第二模型：${config.claudeModel}（${config.claudeBaseUrl}）`
  }
  if (config.activeMode === 'AUTO_FAILOVER') {
    return `第一模型：${config.moonshotModel}（不可用时自动切换第二模型：${config.claudeModel}）`
  }
  return `第一模型：${config.moonshotModel}（${config.moonshotBaseUrl}）`
})

function applyView(data) {
  if (!data) return
  Object.assign(config, data)
  form.moonshotBaseUrl = data.moonshotBaseUrl || 'https://api.moonshot.cn/v1'
  form.moonshotModel = data.moonshotModel || 'kimi-k2.6'
  form.moonshotApiKey = ''
  form.clearMoonshotApiKey = false
  form.activeMode = data.activeMode || (data.fallbackEnabled ? 'AUTO_FAILOVER' : 'SECONDARY_ONLY')
  form.claudeBaseUrl = data.claudeBaseUrl || 'https://ai.axuremart.com/v1'
  form.claudeModel = data.claudeModel || 'gpt-6.1-sol'
  form.claudeApiKey = ''
  form.clearClaudeApiKey = false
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

async function handleSave() {
  if (saving.value) return
  saving.value = true
  try {
    const payload = {
      moonshotBaseUrl: form.moonshotBaseUrl,
      moonshotModel: form.moonshotModel,
      moonshotApiKey: form.moonshotApiKey,
      clearMoonshotApiKey: form.clearMoonshotApiKey,
      fallbackEnabled: form.activeMode !== 'PRIMARY_ONLY',
      activeMode: form.activeMode,
      claudeBaseUrl: form.claudeBaseUrl,
      claudeModel: form.claudeModel,
      claudeApiKey: form.claudeApiKey,
      clearClaudeApiKey: form.clearClaudeApiKey
    }
    const res = await request.put('/system-settings/planning-models', payload)
    applyView(res.data)
    message.success('规划模型配置及调用模式已保存并生效')
  } finally {
    saving.value = false
  }
}

const logsLoading = ref(false)
const callLogs = ref([])
const logTimeRange = ref([dayjs().subtract(7, 'day').startOf('day'), dayjs().endOf('day')])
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
  { title: '通道 / 模型', dataIndex: 'modelName', width: 200 },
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
  if (provider === 'PRIMARY') return '第一模型'
  if (provider === 'SECONDARY') return '第二模型'
  if (provider === 'EXTERNAL') return '外部端点'
  return provider || '—'
}

function providerColor(provider) {
  if (provider === 'PRIMARY') return 'cyan'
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
  logTimeRange.value = [dayjs().subtract(7, 'day').startOf('day'), dayjs().endOf('day')]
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
