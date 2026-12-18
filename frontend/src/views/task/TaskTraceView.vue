<template>
  <a-row :gutter="16">
    <a-col :span="9">
      <!-- 对应5.7.1界面元素：任务编号、时间范围、任务族/状态筛选 -->
      <a-space direction="vertical" style="width: 100%; margin-bottom: 12px">
        <a-input v-model:value="filters.taskCode" placeholder="任务编号（支持模糊查询）" :maxlength="32" allow-clear @pressEnter="fetchList" />
        <a-range-picker v-model:value="timeRange" format="YYYY-MM-DD" style="width: 100%" />
        <a-select v-model:value="filters.taskFamily" placeholder="任务族" allow-clear style="width: 100%">
          <a-select-option v-for="d in taskDefinitions" :key="d.definitionCode" :value="d.definitionCode">{{ d.taskName }}</a-select-option>
        </a-select>
        <a-select v-model:value="filters.status" placeholder="任务状态" allow-clear style="width: 100%">
          <a-select-option v-for="s in filterStatusOptions" :key="s.key" :value="s.key">{{ s.label }}</a-select-option>
        </a-select>
        <div style="display: flex; gap: 8px">
          <a-button type="primary" style="flex: 1" @click="fetchList">查询</a-button>
          <a-button style="flex: 1" @click="handleReset">重置</a-button>
        </div>
      </a-space>

      <!-- 异常路径2a：查询条件命中记录为空，展示空态提示 -->
      <a-empty v-if="!taskList.length" description="未查询到符合条件的任务" />
      <a-list v-else :dataSource="taskList" size="small" :bordered="true" style="max-height: 640px; overflow-y: auto">
        <template #renderItem="{ item }">
          <a-list-item :class="{ 'selected-item': item.id === selectedTaskId }" style="cursor: pointer" @click="selectTask(item)">
            <a-list-item-meta :description="item.taskGoal">
              <template #title>{{ item.taskCode }} · {{ statusLabel(item.status) }}</template>
            </a-list-item-meta>
            <span>{{ formatDateTime(item.createdAt) }}</span>
          </a-list-item>
        </template>
      </a-list>
    </a-col>

    <a-col :span="15">
      <a-empty v-if="!selectedTaskId" description="请从左侧选择一个任务查看完整过程追溯" />
      <div v-else>
        <a-space style="margin-bottom: 12px">
          <router-link :to="`/tasks/${selectedTaskId}`">在任务详情中查看（含步骤分配与处置操作）</router-link>
        </a-space>

        <!-- 对应5.7.1界面元素：计划版本列表，须保留全部历史版本（业务规则4） -->
        <a-card title="计划版本列表" size="small" v-if="planVersions.length">
          <a-collapse>
            <a-collapse-panel v-for="pv in planVersions" :key="pv.versionNo" :id="`plan-version-${pv.id}`"
                               :header="`版本${pv.versionNo}（${sourceLabel(pv.source)}） - 冻结时间: ${formatDateTime(pv.frozenAt, '未冻结')} - 可执行步骤数: ${pv.planSteps?.length ?? 0}`">
              <a-descriptions bordered :column="2" size="small">
                <a-descriptions-item label="结构校验">{{ checkLabel(pv.structureCheckResult) }}</a-descriptions-item>
                <a-descriptions-item label="能力校验">{{ checkLabel(pv.capabilityCheckResult) }}</a-descriptions-item>
                <a-descriptions-item label="约束校验">{{ checkLabel(pv.constraintCheckResult) }}</a-descriptions-item>
                <a-descriptions-item label="风险等级" v-if="pv.riskLevel">{{ pv.riskLevel }}</a-descriptions-item>
                <a-descriptions-item label="判定依据" :span="2" v-if="pv.judgmentBasis">{{ pv.judgmentBasis }}</a-descriptions-item>
              </a-descriptions>
              <!-- 每个版本（包括被重规划或降级替换的历史版本）都展示步骤和校验错误（DEF-S3-008、F027.R01） -->
              <a-alert v-if="pv.validationErrors?.length" type="error" show-icon style="margin-top: 8px" message="校验错误清单">
                <template #description>
                  <ul style="margin: 0; padding-left: 18px">
                    <li v-for="(err, i) in pv.validationErrors" :key="i">
                      [{{ err.errorType }}] 步骤{{ err.stepSeq ?? '—' }}：{{ err.description }}（{{ err.reasonCode }}）
                    </li>
                  </ul>
                </template>
              </a-alert>
              <p style="margin: 8px 0 4px"><b>步骤明细（{{ pv.planSteps?.length ?? 0 }}步）：</b></p>
              <a-table :dataSource="pv.planSteps || []" :columns="planStepColumns" rowKey="stepSeq" size="small"
                       :pagination="false" :data-testid="`plan-steps-${pv.versionNo}`" />
            </a-collapse-panel>
          </a-collapse>
        </a-card>

        <!-- DEF-S3-110: 只要选中任务即展示局部重规划版本对比卡片，初始阶段显示 0 / 1，重规划后显示 1 / 1 -->
        <a-card v-if="selectedTask" title="局部重规划版本对比" size="small" style="margin-top: 12px">
          <a-descriptions bordered :column="1" size="small">
            <a-descriptions-item label="使用次数">{{ selectedTask.replanUsed ? '1 / 1' : '0 / 1' }}</a-descriptions-item>
            <a-descriptions-item label="触发原因">{{ selectedTask.replanningReason || '未触发局部重规划' }}</a-descriptions-item>
            <a-descriptions-item label="先行恢复与影响结论">
              {{ recoveryAndImpactSummary }}
            </a-descriptions-item>
            <a-descriptions-item label="版本链接">
              <a-space v-if="planVersions.length">
                <a v-for="pv in planVersions" :key="pv.id" :href="`#plan-version-${pv.id}`">版本{{ pv.versionNo }}</a>
              </a-space>
              <span v-else>无</span>
            </a-descriptions-item>
            <a-descriptions-item label="保留的已完成结果">
              <pre>{{ JSON.stringify(preservedResults, null, 2) }}</pre>
            </a-descriptions-item>
          </a-descriptions>
        </a-card>

        <!-- 对应5.7.1界面元素：最终结果 -->
        <a-card title="最终结果" size="small" style="margin-top: 12px">
          <a-descriptions bordered :column="1" size="small">
            <a-descriptions-item label="任务终态">{{ statusLabel(selectedTask?.status) }}</a-descriptions-item>
            <a-descriptions-item label="完成/更新时间">{{ formatDateTime(selectedTask?.updatedAt) }}</a-descriptions-item>
            <a-descriptions-item label="结果摘要">{{ resultSummary }}</a-descriptions-item>
          </a-descriptions>
        </a-card>

        <!-- 对应5.7.1界面元素：事件类型筛选（多选，默认全选）、事件时间线 -->
        <a-card title="事件时间线" size="small" style="margin-top: 12px">
          <a-select v-model:value="eventTypeFilter" mode="multiple" allow-clear placeholder="按事件类型筛选（默认全部）"
                    style="width: 100%; margin-bottom: 12px" :options="eventTypeOptions" />
          <a-empty v-if="!filteredEvents.length" description="暂无事件记录" />
          <a-timeline v-else>
            <a-timeline-item v-for="e in filteredEvents" :key="e.id">
              {{ formatDateTime(e.occurredAt) }} - <b>{{ translateEventType(e.eventType) }}</b> - {{ triggerLabel(e.trigger) }}
              <span v-if="e.reasonCode" style="color: #fa8c16">（原因：{{ translateEventReasonCode(e.reasonCode) }}）</span>
              <div v-if="e.detailSummary">{{ replaceCapabilityCodesInText(e.detailSummary) }}</div>
            </a-timeline-item>
          </a-timeline>
        </a-card>
      </div>
    </a-col>
  </a-row>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import dayjs from 'dayjs'
import { listTasks, getTask, getTaskEvents, getPlanVersions, getStepAssignments, listTaskExceptions } from '../../api/task'
import { listTaskDefinitions } from '../../api/taskDefinition'
import { capabilityLabel, replaceCapabilityCodesInText } from '../../constants/capability'
import { translateEventType, translateEventReasonCode } from '../../constants/taskDisplay'
import { formatDateTime } from '../../utils/dateTime'

const filters = reactive({ taskCode: '', taskFamily: undefined, status: undefined })
const taskDefinitions = ref([])
async function fetchTaskDefinitions() {
  const resp = await listTaskDefinitions()
  taskDefinitions.value = resp.data
}
// 对应5.7.1界面元素"时间范围"默认值：近7日
const timeRange = ref([dayjs().subtract(7, 'day').startOf('day'), dayjs().endOf('day')])
const taskList = ref([])
const selectedTaskId = ref(null)
const selectedTask = ref(null)
const planVersions = ref([])
const events = ref([])
const eventTypeFilter = ref([])
const taskExceptions = ref([])
const stepAssignments = ref([])

function safeJsonParse(val) {
  if (!val) return val
  if (typeof val === 'object') return val
  try { return JSON.parse(val) } catch { return val }
}

const statusOptions = [
  { key: 'PLANNING', label: '待规划' }, { key: 'SUPERVISING', label: '监督判定中' },
  { key: 'PENDING_ASSIGNMENT', label: '待分配' }, { key: 'DOWNGRADING', label: '降级执行中' },
  { key: 'EXECUTING', label: '执行中' }, { key: 'COMPLETED', label: '已完成' },
  { key: 'FAILED', label: '失败' }, { key: 'PENDING_MANUAL', label: '待人工处理' },
  { key: 'MANUAL_TERMINATED', label: '已人工终止' }
]
const filterStatusOptions = statusOptions.filter((s) => !['SUPERVISING', 'PENDING_ASSIGNMENT', 'DOWNGRADING'].includes(s.key))

function statusLabel(status) {
  return statusOptions.find((s) => s.key === status)?.label || status
}
const planStepColumns = [
  { title: '步骤', dataIndex: 'stepSeq', width: 60 },
  { title: '步骤目标', dataIndex: 'stepGoal' },
  { title: '所需能力', dataIndex: 'capabilityType', customRender: ({ text }) => capabilityLabel(text) },
  { title: '前置条件', dataIndex: 'precondition' },
  { title: '完成条件', dataIndex: 'completionCondition' },
  { title: '失败处理', dataIndex: 'failureHandling' }
]
function sourceLabel(source) {
  return source === 'BASELINE_TEMPLATE' ? '基线模板' : '自主规划'
}
function checkLabel(result) {
  if (!result) return '未执行'
  return result === 'PASS' ? '通过' : '不通过'
}
function triggerLabel(trigger) {
  return trigger === 'OPERATOR' ? '操作人' : '系统'
}

const IN_PROGRESS_STATUSES = ['PLANNING', 'SUPERVISING', 'PENDING_ASSIGNMENT', 'DOWNGRADING', 'EXECUTING']
const resultSummary = computed(() => {
  const t = selectedTask.value
  if (!t) return '—'
  const reason = t.failureReason || t.downgradeReason || t.manualTerminateReason
  if (reason) return reason
  if (t.status === 'COMPLETED') return '全部步骤完成条件均已满足，任务正常完成'
  if (t.status === 'PENDING_MANUAL') return '任务待人工处理，暂无自动结果摘要'
  if (IN_PROGRESS_STATUSES.includes(t.status)) return '任务正常推进中，尚未产生最终结果'
  return '—'
})

// 事件类型选项按当前任务实际出现过的类型动态生成，避免维护一份可能过时的全量枚举
const eventTypeOptions = computed(() =>
  [...new Set(events.value.map((e) => e.eventType))].map((t) => ({ value: t, label: translateEventType(t) }))
)
const filteredEvents = computed(() => {
  if (!eventTypeFilter.value.length) return events.value
  return events.value.filter((e) => eventTypeFilter.value.includes(e.eventType))
})

// DEF-S3-110 & DEF-S3-112: 真实呈现先行恢复事实与影响结论，严禁无中生有合成未发生的恢复动作
const recoveryAndImpactSummary = computed(() => {
  const parts = []
  for (const ex of taskExceptions.value) {
    const act = ex.recoveryAction ? `恢复动作: ${ex.recoveryAction}` : ''
    const res = ex.recoveryResult ? `结果: ${ex.recoveryResult}` : ''
    const imp = ex.impactConclusion ? `影响结论: ${ex.impactConclusion}` : ''
    const row = [act, res, imp].filter(Boolean).join('，')
    if (row && !parts.includes(row)) parts.push(row)
  }
  const relevantEvents = events.value.filter(e =>
    ['STEP_RETRY_DISPATCHED', 'STEP_FAILED', 'STEP_TIMEOUT_DETECTED', 'AGENT_OFFLINE_DETECTED',
     'CAPABILITY_GAP', 'ASSIGNMENT_FAILED', 'EXCEPTION_RECOVERY_FAILED', 'EXCEPTION_RECOVERED',
     'PLAN_CONTINUATION_JUDGED', 'REPLANNING_TRIGGERED', 'REPLAN_FAILED', 'REPLAN_SUCCEEDED',
     'TASK_PENDING_MANUAL'].includes(e.eventType)
  )
  for (const e of relevantEvents) {
    const text = `${e.eventType}：${e.detailSummary || e.reasonCode || '无摘要'}`
    if (!parts.includes(text)) parts.push(text)
  }
  if (!parts.length) {
    return '无先行异常与恢复记录'
  }
  return parts.join('；')
})

// DEF-S3-110: 保留的已完成结果在未生成新版本（例如超额/超时回滚转人工）时，从已持久化的分配记录兜底提取
const preservedResults = computed(() => {
  const fromVersion = (planVersions.value.at(-1)?.planSteps || [])
    .filter(step => step.executionResult != null)
    .map(step => ({
      stepSeq: step.stepSeq,
      capabilityType: capabilityLabel(step.capabilityType),
      executionResult: step.executionResult,
      outputParams: safeJsonParse(step.outputParams),
      originalCommandId: step.originalCommandId || step.commandId
    }))
  if (fromVersion.length > 0) {
    return fromVersion
  }
  const firstVersionSteps = planVersions.value[0]?.planSteps || []
  return (stepAssignments.value || [])
    .filter(a => a.stepStatus === 'COMPLETED')
    .map(a => {
      const stepMeta = firstVersionSteps.find(s => s.stepSeq === a.stepSeq) || {}
      return {
        stepSeq: a.stepSeq,
        capabilityType: capabilityLabel(a.capabilityType || stepMeta.capabilityType),
        executionResult: a.executionResult || 'SUCCESS',
        outputParams: safeJsonParse(a.outputParams),
        originalCommandId: a.commandId || a.executeCommandId
      }
    })
})

function handleReset() {
  filters.taskCode = ''
  filters.taskFamily = undefined
  filters.status = undefined
  timeRange.value = [dayjs().subtract(7, 'day').startOf('day'), dayjs().endOf('day')]
  fetchList()
}

async function fetchList() {
  const params = { taskCode: filters.taskCode || undefined, taskFamily: filters.taskFamily, status: filters.status, size: 200 }
  if (timeRange.value?.length === 2) {
    params.createdFrom = timeRange.value[0].startOf('day').format('YYYY-MM-DDTHH:mm:ss')
    params.createdTo = timeRange.value[1].endOf('day').format('YYYY-MM-DDTHH:mm:ss')
  }
  const resp = await listTasks(params)
  taskList.value = resp.data.content || resp.data
  // 异常路径3c：若此前选中的任务不在新的查询结果中，清空右侧详情，避免展示与筛选条件不符的追溯信息
  if (selectedTaskId.value && !taskList.value.some((t) => t.id === selectedTaskId.value)) {
    selectedTaskId.value = null
    selectedTask.value = null
    taskExceptions.value = []
    stepAssignments.value = []
  }
}

async function selectTask(item) {
  selectedTaskId.value = item.id
  eventTypeFilter.value = []
  const [taskResp, eventsResp, planResp, exceptionsResp, assignmentsResp] = await Promise.all([
    getTask(item.id),
    getTaskEvents(item.id),
    getPlanVersions(item.id),
    listTaskExceptions({ taskId: item.id }).catch(() => ({ data: [] })),
    getStepAssignments(item.id).catch(() => ({ data: [] }))
  ])
  selectedTask.value = taskResp.data
  events.value = eventsResp.data
  planVersions.value = planResp.data
  taskExceptions.value = exceptionsResp.data || []
  stepAssignments.value = assignmentsResp.data || []
}

onMounted(() => {
  fetchList()
  fetchTaskDefinitions()
})
</script>

<style scoped>
.selected-item {
  background-color: #e6f4ff;
}
</style>
