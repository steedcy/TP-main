<template>
  <div>
    <a-space style="margin-bottom: 16px" wrap>
      <a-input v-model:value="filters.username" placeholder="操作人" allow-clear style="width: 140px" @pressEnter="handleSearch" />
      <a-select v-model:value="filters.operationType" placeholder="操作类型" allow-clear style="width: 200px">
        <a-select-option v-for="opt in operationTypeOptions" :key="opt.value" :value="opt.value">{{ opt.label }}</a-select-option>
      </a-select>
      <a-select v-model:value="filters.operationResult" placeholder="操作结果" allow-clear style="width: 120px">
        <a-select-option v-for="opt in operationResultOptions" :key="opt.value" :value="opt.value">{{ opt.label }}</a-select-option>
      </a-select>
      <a-range-picker v-model:value="timeRange" format="YYYY-MM-DD" />
      <a-button type="primary" @click="handleSearch">查询</a-button>
      <a-button @click="handleReset">重置</a-button>
    </a-space>

    <a-table :dataSource="list" :columns="columns" rowKey="id" :pagination="pagination" @change="handleTableChange">
      <template #bodyCell="{ column, record }">
        <template v-if="column.dataIndex === 'operationType'">
          {{ typeLabel(record.operationType) }}
        </template>
        <template v-else-if="column.dataIndex === 'operationResult'">
          <a-tag :color="resultMeta(record.operationResult).color">
            {{ resultMeta(record.operationResult).label }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'action'">
          <a @click="openDetail(record)">详情</a>
        </template>
      </template>
    </a-table>

    <!-- 对应5.7.2界面元素"详情"：变更前后关键字段摘要，凭据类字段已由后端掩码，不提供原值查看入口 -->
    <a-modal v-model:open="detailVisible" title="操作详情" :width="760" :footer="null">
      <a-descriptions bordered :column="2" size="small" v-if="detailRecord">
        <a-descriptions-item label="操作时间">{{ formatDateTime(detailRecord.createdAt) }}</a-descriptions-item>
        <a-descriptions-item label="操作人">{{ detailRecord.username }}（{{ detailRecord.role || '—' }}）</a-descriptions-item>
        <a-descriptions-item label="操作类型">{{ typeLabel(detailRecord.operationType) }}</a-descriptions-item>
        <a-descriptions-item label="操作结果">
          <a-tag :color="resultMeta(detailRecord.operationResult).color">
            {{ resultMeta(detailRecord.operationResult).label }}
          </a-tag>
        </a-descriptions-item>
        <a-descriptions-item label="操作对象" :span="2">{{ detailRecord.operationTarget || '—' }}</a-descriptions-item>
        <a-descriptions-item label="来源IP" :span="2">{{ detailRecord.sourceIp || '—' }}</a-descriptions-item>
      </a-descriptions>

      <template v-if="parsedDetail">
        <template v-if="hasBeforeAfter">
          <p class="detail-section-title"><b>变更前后关键字段摘要：</b></p>
          <a-row :gutter="12">
            <a-col :span="12">
              <div class="diff-panel">
                <div class="diff-panel-header">变更前</div>
                <pre v-if="parsedDetail.before !== null && parsedDetail.before !== undefined" class="diff-pre">{{ formatJson(parsedDetail.before) }}</pre>
                <div v-else class="diff-empty">无（新增操作）</div>
              </div>
            </a-col>
            <a-col :span="12">
              <div class="diff-panel">
                <div class="diff-panel-header">变更后</div>
                <pre v-if="parsedDetail.after !== null && parsedDetail.after !== undefined" class="diff-pre">{{ formatJson(parsedDetail.after) }}</pre>
                <div v-else class="diff-empty">无（删除操作）</div>
              </div>
            </a-col>
          </a-row>
          <div v-if="extraDetailFields" class="extra-detail-block">
            <p class="detail-section-title"><b>附加说明：</b></p>
            <pre class="diff-pre">{{ formatJson(extraDetailFields) }}</pre>
          </div>
        </template>
        <template v-else>
          <p class="detail-section-title"><b>操作摘要：</b></p>
          <pre class="diff-pre">{{ formatJson(parsedDetail) }}</pre>
        </template>
      </template>
      <a-empty v-else style="margin-top: 12px" description="本条记录未附带详情" />
    </a-modal>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import dayjs from 'dayjs'
import { listOperationLogs } from '../../api/operation'
import { formatDateTime } from '../../utils/dateTime'

const list = ref([])
const filters = reactive({ username: '', operationType: undefined, operationResult: undefined })
// 对应5.7.2界面元素"时间范围"默认值：近7日
const timeRange = ref([dayjs().subtract(6, 'day').startOf('day'), dayjs().endOf('day')])
const pagination = reactive({ current: 1, pageSize: 20, total: 0, showSizeChanger: true })
const detailVisible = ref(false)
const detailRecord = ref(null)

const operationResultOptions = [
  { value: 'SUCCESS', label: '成功', color: 'green' },
  { value: 'FAILED', label: '失败', color: 'red' },
  { value: 'CANCELLED', label: '已取消', color: 'orange' },
  { value: 'INTERCEPTED', label: '已拦截', color: 'volcano' }
]

function resultMeta(result) {
  return operationResultOptions.find((o) => o.value === result) || { label: result || '未知', color: 'default' }
}

// 对应5.7.2界面元素"操作类型"下拉：登录、退出、设备配置、能力启停、模板启停、
// 任务定义变更、风险规则变更、人工终止、人工处置，映射到后端实际写入的operationType值
const operationTypeOptions = [
  { value: 'LOGIN', label: '登录' },
  { value: 'LOGOUT', label: '退出' },
  { value: 'ACCOUNT_LOCKED', label: '账号锁定' },
  { value: 'ACCESS_DENIED', label: '越权访问' },
  { value: 'FORCE_BYPASS_ATTEMPT', label: '强行放行拦截' },
  { value: 'DEVICE_CREATE', label: '设备配置-新增' },
  { value: 'DEVICE_UPDATE', label: '设备配置-修改' },
  { value: 'DEVICE_DELETE', label: '设备配置-删除' },
  { value: 'DEVICE_CONNECTION_TEST', label: '设备配置-连接测试' },
  { value: 'DEVICE_STATUS_CHANGE', label: '设备配置-启停' },
  { value: 'DEVICE_AGENT_CREATE', label: '设备代理-创建' },
  { value: 'DEVICE_AGENT_ENABLE', label: '设备代理-启用' },
  { value: 'DEVICE_AGENT_DISABLE', label: '设备代理-停用' },
  { value: 'DEVICE_AGENT_ARCHIVE', label: '设备代理-归档' },
  { value: 'HEARTBEAT_TIMEOUT_UPDATE', label: '心跳超时阈值变更' },
  { value: 'DEVICE_CAPABILITY_CREATE', label: '能力-新增' },
  { value: 'DEVICE_CAPABILITY_UPDATE', label: '能力-修改' },
  { value: 'DEVICE_CAPABILITY_TEST', label: '能力-测试' },
  { value: 'DEVICE_CAPABILITY_STATUS_CHANGE', label: '能力启停' },
  { value: 'CAPABILITY_TEMPLATE_CREATE', label: '能力模板-新增' },
  { value: 'CAPABILITY_TEMPLATE_UPDATE', label: '能力模板-修改' },
  { value: 'CAP_TEMPLATE_STATUS_CHANGE', label: '能力模板启停' },
  { value: 'CAPABILITY_TEMPLATE_DELETE', label: '能力模板-删除' },
  { value: 'DEVICE_TYPE_BOUNDARY_UPDATE', label: '能力边界配置变更' },
  { value: 'BASELINE_TEMPLATE_CREATE', label: '基线模板-新增' },
  { value: 'BASELINE_TEMPLATE_UPDATE', label: '基线模板-修改' },
  { value: 'BASELINE_TEMPLATE_ENABLE', label: '模板启用' },
  { value: 'BASELINE_TEMPLATE_DISABLE', label: '模板停用' },
  { value: 'BASELINE_TEMPLATE_DELETE', label: '基线模板-删除' },
  { value: 'BASELINE_TEMPLATE_DRY_RUN', label: '基线模板-试运行' },
  { value: 'BASELINE_TEMPLATE_DRY_RUN_RESULT', label: '基线模板-试运行结果' },
  { value: 'TASK_DEFINITION_CREATE', label: '任务定义-新增' },
  { value: 'TASK_DEFINITION_UPDATE', label: '任务定义-修改' },
  { value: 'TASK_DEFINITION_ENABLE', label: '任务定义-启用' },
  { value: 'TASK_DEFINITION_DISABLE', label: '任务定义-停用' },
  { value: 'TASK_DEFINITION_DELETE', label: '任务定义-删除' },
  { value: 'PLANNING_MODEL_CONFIG_UPDATE', label: '规划模型配置变更' },
  { value: 'RISK_RULE_CHANGE', label: '风险规则变更' },
  { value: 'TASK_SUBMIT', label: '任务提交' },
  { value: 'TASK_CANCEL', label: '任务取消' },
  { value: 'TASK_TERMINATE', label: '人工终止' },
  { value: 'TASK_MANUAL_ACTION', label: '人工处置' },
  { value: 'MANUAL_HANDLING', label: '账号解锁（人工处置）' },
  { value: 'USER_CREATE', label: '账号创建' },
  { value: 'USER_UPDATE', label: '账号编辑' },
  { value: 'USER_DELETE', label: '账号删除' },
  { value: 'PASSWORD_RESET', label: '密码重置' },
  { value: 'USER_STATUS_CHANGE', label: '账号启停' }
]

const columns = [
  { title: '操作时间', dataIndex: 'createdAt', customRender: ({ text }) => formatDateTime(text) },
  { title: '操作人', dataIndex: 'username' },
  { title: '角色', dataIndex: 'role' },
  { title: '操作类型', dataIndex: 'operationType' },
  { title: '操作对象', dataIndex: 'operationTarget' },
  { title: '结果', dataIndex: 'operationResult' },
  { title: '来源IP', dataIndex: 'sourceIp' },
  { title: '操作', key: 'action' }
]

function typeLabel(type) {
  return operationTypeOptions.find((o) => o.value === type)?.label || type
}

const parsedDetail = computed(() => {
  if (!detailRecord.value?.detail) return null
  try {
    return JSON.parse(detailRecord.value.detail)
  } catch {
    return null
  }
})

const hasBeforeAfter = computed(() => {
  const d = parsedDetail.value
  return Boolean(d && typeof d === 'object' && !Array.isArray(d) && ('before' in d || 'after' in d))
})

const extraDetailFields = computed(() => {
  if (!hasBeforeAfter.value) return null
  const extra = {}
  for (const [k, v] of Object.entries(parsedDetail.value)) {
    if (k !== 'before' && k !== 'after') {
      extra[k] = v
    }
  }
  return Object.keys(extra).length > 0 ? extra : null
})

function formatJson(obj) {
  return JSON.stringify(obj, null, 2)
}

function openDetail(record) {
  detailRecord.value = record
  detailVisible.value = true
}

async function fetchList() {
  const params = {
    username: filters.username,
    operationType: filters.operationType,
    operationResult: filters.operationResult,
    page: pagination.current,
    size: pagination.pageSize
  }
  if (timeRange.value?.length === 2) {
    params.startTime = timeRange.value[0].startOf('day').format('YYYY-MM-DDTHH:mm:ss')
    params.endTime = timeRange.value[1].endOf('day').format('YYYY-MM-DDTHH:mm:ss')
  }
  const resp = await listOperationLogs(params)
  list.value = resp.data.content || resp.data
  pagination.total = resp.data.totalElements || 0
}

function handleSearch() {
  pagination.current = 1
  fetchList()
}

function handleReset() {
  filters.username = ''
  filters.operationType = undefined
  filters.operationResult = undefined
  timeRange.value = [dayjs().subtract(6, 'day').startOf('day'), dayjs().endOf('day')]
  pagination.current = 1
  fetchList()
}

function handleTableChange(pag) {
  pagination.current = pag.current
  pagination.pageSize = pag.pageSize
  fetchList()
}

onMounted(fetchList)
</script>

<style scoped>
.detail-section-title {
  margin: 14px 0 8px;
}
.diff-panel {
  border: 1px solid #f0f0f0;
  border-radius: 6px;
  overflow: hidden;
  background: #fafafa;
}
.diff-panel-header {
  padding: 6px 12px;
  font-weight: 600;
  font-size: 13px;
  background: #f5f5f5;
  border-bottom: 1px solid #f0f0f0;
}
.diff-pre {
  margin: 0;
  padding: 10px 12px;
  font-size: 12px;
  max-height: 300px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
  background: #fafafa;
}
.diff-empty {
  padding: 16px 12px;
  color: #8c8c8c;
  font-size: 13px;
}
.extra-detail-block {
  margin-top: 8px;
}
</style>
