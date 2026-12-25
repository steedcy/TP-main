<template>
  <div>
    <div class="page-heading">
      <div>
        <h2>仿真场景控制</h2>
      <p>启动或停止仿真体、设置执行场景，并查看最近的设备事件与命令记录。</p>
      </div>
      <a-button @click="load" :loading="loading">刷新</a-button>
    </div>

    <a-alert
      message="停止仿真体会暂停心跳并拒绝新的业务命令；运行进程仍保留，以便管理端恢复。故障场景会影响后续任务，演示结束后可切回成功场景。"
      type="info"
      show-icon
      style="margin-bottom: 16px"
    />

    <a-card title="端到端演示任务" style="margin-bottom: 16px">
      <a-row :gutter="16">
        <a-col v-for="demo in demos" :key="demo.key" :span="8">
          <div class="demo-card">
            <strong>{{ demo.title }}</strong>
            <p>{{ demo.description }}</p>
            <div v-if="demo.key === 'flight'" style="margin-bottom: 8px; display: flex; gap: 6px; align-items: center; flex-wrap: wrap; font-size: 12px;">
              <span>旅客坐标：</span>
              <a-input-number v-model:value="flightPassengerX" size="small" :min="0" :max="2000" style="width: 74px" />
              <span>,</span>
              <a-input-number v-model:value="flightPassengerY" size="small" :min="0" :max="600" style="width: 78px" />
            </div>
            <a-button type="primary" :loading="submitting === demo.key" :disabled="!hasOnlineTypes(demo.requiredTypes)" @click="submitDemo(demo)">
              提交演示任务
            </a-button>
            <small v-if="!hasOnlineTypes(demo.requiredTypes)">请先接入并启用所需类型的在线仿真体</small>
          </div>
        </a-col>
      </a-row>
    </a-card>

    <a-card title="模拟行李测量事件触发（SRS_F024 / NT-S3-004）" style="margin-bottom: 16px" data-testid="measurement-event-card">
      <p style="color: #666; margin-bottom: 12px">
        对应 SRS 5.6.3 / SRS_F024：模拟行李测量设备自动上传测量事件。非超规测量留痕后直接完成；超规测量自动触发超规处置规划。
      </p>
      <a-form layout="inline" style="margin-bottom: 12px; row-gap: 8px;">
        <a-form-item label="行李位置">
          <a-input v-model:value="measurementForm.baggageLocation" style="width: 140px" placeholder="如 MEASURE_WEST" />
        </a-form-item>
        <a-form-item label="长 (cm)">
          <a-input-number v-model:value="measurementForm.length" :min="1" :max="500" style="width: 90px" />
        </a-form-item>
        <a-form-item label="宽 (cm)">
          <a-input-number v-model:value="measurementForm.width" :min="1" :max="500" style="width: 90px" />
        </a-form-item>
        <a-form-item label="高 (cm)">
          <a-input-number v-model:value="measurementForm.height" :min="1" :max="500" style="width: 90px" />
        </a-form-item>
        <a-form-item label="重量 (kg)">
          <a-input-number v-model:value="measurementForm.weight" :min="0.1" :step="0.5" :max="200" style="width: 90px" />
        </a-form-item>
        <a-form-item label="目标柜台（可选）">
          <a-input v-model:value="measurementForm.targetCounter" style="width: 150px" placeholder="选填，默认专柜" />
        </a-form-item>
        <a-form-item>
          <a-space>
            <a-button type="primary" :loading="measurementSubmitting" @click="handleSendMeasurementEvent" data-testid="btn-submit-measurement">触发测量事件</a-button>
            <a-button size="small" @click="fillOversizePreset">填入超规示例</a-button>
            <a-button size="small" @click="fillNormalPreset">填入正常示例</a-button>
          </a-space>
        </a-form-item>
      </a-form>
      <div v-if="lastMeasurementResult" style="font-size: 13px; color: #595959;">
        最新触发结果:
        <a-tag :color="lastMeasurementResult.isOversize ? 'red' : 'green'">
          {{ lastMeasurementResult.isOversize ? '超规行李' : '正常行李' }}
        </a-tag>
        任务状态: <strong>{{ lastMeasurementResult.status }}</strong>
        <router-link v-if="lastMeasurementResult.taskId" :to="`/tasks/${lastMeasurementResult.taskId}`" style="margin-left: 12px">
          查看任务详情 (ID: {{ lastMeasurementResult.taskId }})
        </router-link>
      </div>
    </a-card>

    <a-table :columns="columns" :data-source="simulators" :loading="loading" row-key="deviceCode" :pagination="false">
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'type'">
          {{ typeLabels[record.simulatedDeviceType] || record.simulatedDeviceType }}
        </template>
        <template v-else-if="column.key === 'state'">
          <a-tag :color="record.onlineStatus === 'ONLINE' ? 'green' : 'default'">{{ record.onlineStatus === 'ONLINE' ? '在线' : '离线' }}</a-tag>
          <a-tag>{{ record.workStatus === 'BUSY' ? '执行中' : '空闲' }}</a-tag>
        </template>
        <template v-else-if="column.key === 'coordinate'">
          <span v-if="record.positionX != null && record.positionY != null">
            ({{ record.positionX }}, {{ record.positionY }})
          </span>
          <span v-else>—</span>
        </template>
        <template v-else-if="column.key === 'scenario'">
          <a-tooltip :title="canControlSimulator ? '' : CONTROL_ROLE_TIP">
            <a-select
              :value="record.scenarioResult || 'SUCCESS'"
              style="width: 150px"
              :disabled="!canControlSimulator"
              :options="scenarioOptions(record.simulatedDeviceType)"
              @change="value => changeScenario(record, value)"
            />
          </a-tooltip>
        </template>
        <template v-else-if="column.key === 'actions'">
          <a-space>
            <a-tooltip :title="canControlSimulator ? '' : CONTROL_ROLE_TIP">
              <a-button size="small" :disabled="!canControlSimulator || !record.agentCode || record.onlineStatus === 'ONLINE'" @click="changeOnline(record, 'ONLINE')">启动仿真体</a-button>
            </a-tooltip>
            <a-tooltip :title="canControlSimulator ? '' : CONTROL_ROLE_TIP">
              <a-button size="small" danger :disabled="!canControlSimulator || !record.agentCode || record.onlineStatus !== 'ONLINE'" @click="changeOnline(record, 'OFFLINE')">停止仿真体</a-button>
            </a-tooltip>
            <a-button size="small" @click="showRecords(record)">事件 / 命令</a-button>
          </a-space>
        </template>
        <template v-else-if="column.key === 'reportedAt'">
          {{ formatTime(record.lastReportedAt) }}
        </template>
      </template>
    </a-table>

    <a-modal v-model:open="recordsOpen" :title="`${selected?.deviceName || ''} · 最近记录`" width="900px" :footer="null">
      <a-tabs>
        <a-tab-pane key="events" tab="设备事件">
          <a-table :columns="eventColumns" :data-source="events" row-key="id" size="small" :pagination="eventPagination" @change="handleEventTableChange" />
        </a-tab-pane>
        <a-tab-pane key="commands" tab="命令记录">
          <a-table :columns="commandColumns" :data-source="commands" row-key="id" size="small" :pagination="commandPagination" @change="handleCommandTableChange" />
        </a-tab-pane>
      </a-tabs>
    </a-modal>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import {
  listSimulators, setSimulatorOnline, setSimulatorScenario,
  listSimulatorEvents, listSimulatorCommands
} from '../../api/simulator'
import { submitTask, submitMeasurementEvent } from '../../api/task'
import { capabilityLabel } from '../../constants/capability'
import { useAuthStore } from '../../store/auth'
import { formatDateTime } from '../../utils/dateTime'

const authStore = useAuthStore()
const canControlSimulator = computed(() => authStore.role === 'CONFIG_ADMIN')
const CONTROL_ROLE_TIP = '仅配置管理员可启停仿真体及切换故障场景'

const measurementForm = ref({
  baggageLocation: 'MEASURE_WEST',
  length: 100,
  width: 60,
  height: 40,
  weight: 28,
  targetCounter: 'OVERSIZE_CHECKIN'
})
const flightPassengerX = ref(896)
const flightPassengerY = ref(435)
const measurementSubmitting = ref(false)
const lastMeasurementResult = ref(null)

function fillOversizePreset() {
  measurementForm.value = {
    baggageLocation: 'MEASURE_WEST',
    length: 100,
    width: 60,
    height: 40,
    weight: 28,
    targetCounter: 'OVERSIZE_CHECKIN'
  }
}

function fillNormalPreset() {
  measurementForm.value = {
    baggageLocation: 'MEASURE_EAST',
    length: 50,
    width: 40,
    height: 20,
    weight: 12,
    targetCounter: ''
  }
}

async function handleSendMeasurementEvent() {
  if (!measurementForm.value.baggageLocation?.trim()) {
    message.warning('请填写行李位置')
    return
  }
  measurementSubmitting.value = true
  try {
    const res = await submitMeasurementEvent({
      ...measurementForm.value, dimensionThresholdCm: 158, weightThresholdKg: 32,
      thresholdSource: '附录F-五类设备能力边界清单 2.2 智能行李测量设备能力约束'
    })
    const task = res.data
    const scene = typeof task.sceneParams === 'string'
      ? JSON.parse(task.sceneParams || '{}')
      : (task.sceneParams || {})
    lastMeasurementResult.value = {
      taskId: task.id,
      taskCode: task.taskCode,
      status: task.status,
      isOversize: scene.isOversize === true || scene.isOversize === 'true'
    }
    message.success(`已触发行李测量事件，生成任务：${task.taskCode || task.id}`)
  } catch (err) {
    message.error(err?.response?.data?.message || '触发行李测量事件失败')
  } finally {
    measurementSubmitting.value = false
  }
}



const simulators = ref([])
const loading = ref(false)
const recordsOpen = ref(false)
const selected = ref(null)
const events = ref([])
const commands = ref([])
const eventPagination = reactive({
  current: 1,
  pageSize: 10,
  showSizeChanger: true,
  pageSizeOptions: ['8', '10', '20', '50'],
  hideOnSinglePage: false,
  showTotal: total => `共 ${total} 条`
})
const commandPagination = reactive({
  current: 1,
  pageSize: 10,
  showSizeChanger: true,
  pageSizeOptions: ['8', '10', '20', '50'],
  hideOnSinglePage: false,
  showTotal: total => `共 ${total} 条`
})
const submitting = ref('')
let refreshTimer = null
let unmounted = false

function stopRefreshPoll() {
  if (refreshTimer) {
    clearInterval(refreshTimer)
    refreshTimer = null
  }
}

const typeLabels = {
  SMART_DISPLAY: '智慧航显',
  BAGGAGE_SCANNER: '行李测量设备',
  FLIGHT_DELAY_BOARD: '航延屏',
  MOBILE_ROBOT: '移动服务机器人'
}
const scenarioLabels = {
  SUCCESS: '正常成功',
  FAILED: '执行失败',
  TIMEOUT: '执行超时',
  NO_FEEDBACK: '静默无反馈',
  NO_OBJECT: '无待测物件',
  LOST_TARGET: '陪同目标丢失'
}
const demos = [
  {
    key: 'flight', title: '航班变更与旅客引导',
    description: '航延屏发布变更，航显展示引导，机器人通知并引导至4号登机口(GATE_04)。',
    requiredTypes: ['FLIGHT_DELAY_BOARD', 'SMART_DISPLAY', 'MOBILE_ROBOT'],
    taskFamily: 'FLIGHT_CHANGE_RESPONSE',
    sceneParams: {
      eventSource: 'MANUAL_FORM', flightNumber: 'CA1234', changeType: 'DELAY',
      newGate: 'GATE_04', changeDescription: '虚构航班CA1234延误30分钟，变更至4号登机口(GATE_04)'
    },
    taskGoal: '虚构航班CA1234原计划22:30，延误30分钟至23:00，请通过航延屏发布变更、智慧航显发布提示，并由机器人引导旅客前往4号登机口(GATE_04)。'
  },
  {
    key: 'baggage', title: '超规行李处置',
    description: '测量智能行李测量点01(MEASURE_WEST)行李尺寸重量，超规时引导至超规行李托运处(OVERSIZE_CHECKIN)。',
    requiredTypes: ['BAGGAGE_SCANNER', 'SMART_DISPLAY', 'MOBILE_ROBOT'],
    taskFamily: 'OVERSIZE_BAGGAGE_HANDLING',
    sceneParams: { baggageLocation: 'MEASURE_WEST', targetCounter: 'OVERSIZE_CHECKIN' },
    taskGoal: '请测量智能行李测量点01(MEASURE_WEST)当前行李的长宽高和重量；超规时上报告警、由智慧航显发布超规行李托运处(OVERSIZE_CHECKIN)办理提示，并由移动机器人提供导航；正常行李留存测量结果后结束。'
  },
  {
    key: 'escort', title: '特殊旅客陪同',
    description: '航显发布会合提示，机器人至服务台(SERVICE_DESK)会合并陪同前往4号登机口(GATE_04)。',
    requiredTypes: ['SMART_DISPLAY', 'MOBILE_ROBOT'],
    taskFamily: 'SPECIAL_PASSENGER_SERVICE',
    sceneParams: { assistanceType: '轮椅陪同', origin: 'SERVICE_DESK', destination: 'GATE_04' },
    taskGoal: '请为虚构轮椅旅客在服务台(SERVICE_DESK)通过智慧航显显示会合提示、通知现场人员，并安排服务机器人前往会合后陪同旅客前往4号登机口(GATE_04)。'
  }
]
const columns = [
  { title: '设备编码', dataIndex: 'deviceCode', key: 'deviceCode' },
  { title: '仿真设备', dataIndex: 'deviceName', key: 'deviceName' },
  { title: '模拟类型', key: 'type' },
  { title: '设备状态', key: 'state' },
  { title: '坐标', key: 'coordinate', width: 130 },
  { title: '执行场景', key: 'scenario' },
  { title: '最后上报', key: 'reportedAt' },
  { title: '操作', key: 'actions', width: 300 }
]
const eventColumns = [
  { title: '时间', dataIndex: 'occurredAt', key: 'occurredAt', customRender: ({ text }) => formatDateTime(text) },
  { title: '事件', dataIndex: 'eventType', key: 'eventType' },
  { title: '来源', dataIndex: 'trigger', key: 'trigger' },
  { title: '原因码', dataIndex: 'reasonCode', key: 'reasonCode' },
  { title: '说明', dataIndex: 'detailSummary', key: 'detailSummary' }
]
const commandColumns = [
  { title: '命令编号', dataIndex: 'commandId', key: 'commandId' },
  { title: '命令类型', dataIndex: 'commandType', key: 'commandType' },
  { title: '能力', dataIndex: 'capabilityType', key: 'capabilityType', customRender: ({ text }) => text ? capabilityLabel(text) : '—' },
  { title: '任务', dataIndex: 'taskId', key: 'taskId' },
  { title: '状态', dataIndex: 'commandStatus', key: 'commandStatus' },
  { title: '更新时间', dataIndex: 'updatedAt', key: 'updatedAt', customRender: ({ text }) => formatDateTime(text) }
]

function scenarioOptions(type) {
  const values = type === 'BAGGAGE_SCANNER'
    ? ['SUCCESS', 'FAILED', 'TIMEOUT', 'NO_FEEDBACK', 'NO_OBJECT']
    : type === 'MOBILE_ROBOT'
      ? ['SUCCESS', 'FAILED', 'TIMEOUT', 'NO_FEEDBACK', 'LOST_TARGET']
      : ['SUCCESS', 'FAILED', 'TIMEOUT', 'NO_FEEDBACK']
  return values.map(value => ({ value, label: scenarioLabels[value] }))
}

async function load() {
  if (unmounted || loading.value) return
  loading.value = true
  try {
    const res = await listSimulators()
    if (!unmounted) simulators.value = res.data || []
  } catch (err) {
    const status = err?.response?.status
    if (status === 401 || status === 403) stopRefreshPoll()
  } finally {
    if (!unmounted) loading.value = false
  }
}

function hasOnlineTypes(requiredTypes) {
  return requiredTypes.every(type => simulators.value.some(device =>
    device.simulatedDeviceType === type && device.agentStatus === 'ENABLED' && device.onlineStatus === 'ONLINE'
  ))
}

async function submitDemo(demo) {
  submitting.value = demo.key
  try {
    const sceneParams = { ...demo.sceneParams }
    let taskGoal = demo.taskGoal
    if (demo.key === 'flight') {
      const now = new Date()
      const date = [now.getFullYear(), String(now.getMonth() + 1).padStart(2, '0'), String(now.getDate()).padStart(2, '0')].join('-')
      sceneParams.originalTime = date + 'T22:30:00'
      sceneParams.newTime = date + 'T23:00:00'
      const px = Number(flightPassengerX.value ?? 390)
      const py = Number(flightPassengerY.value ?? 3070)
      sceneParams.passengerX = px
      sceneParams.passengerY = py
      sceneParams.origin = `坐标(${px}, ${py})`
      taskGoal = `虚构航班CA1234原计划22:30，延误30分钟至23:00。旅客当前位于坐标(${px}, ${py})，请先由航延屏发布航班延误信息，然后由智慧航显展示当前位置(${px}, ${py})到登机口13的引导线路图，再安排移动服务机器人陪同旅客前往登机口13。`
    }
    const response = await submitTask({ taskGoal, taskFamily: demo.taskFamily, sceneParams })
    const task = response.data
    message.success(`已提交演示任务${task?.taskCode ? `：${task.taskCode}` : ''}`)
  } finally { submitting.value = '' }
}

async function changeOnline(record, value) {
  if (!canControlSimulator.value) return
  await setSimulatorOnline(record.deviceCode, value)
  if (unmounted) return
  message.success(value === 'ONLINE' ? '仿真体已启动' : '仿真体已停止')
  await load()
}

async function changeScenario(record, value) {
  if (!canControlSimulator.value) return
  await setSimulatorScenario(record.deviceCode, value)
  if (unmounted) return
  message.success(`仿真场景已设为${scenarioLabels[value]}`)
  await load()
}

function handleEventTableChange(pagination) {
  if (pagination?.pageSize && pagination.pageSize !== eventPagination.pageSize) {
    eventPagination.pageSize = pagination.pageSize
    eventPagination.current = 1
  } else if (pagination?.current) {
    eventPagination.current = pagination.current
  }
}

function handleCommandTableChange(pagination) {
  if (pagination?.pageSize && pagination.pageSize !== commandPagination.pageSize) {
    commandPagination.pageSize = pagination.pageSize
    commandPagination.current = 1
  } else if (pagination?.current) {
    commandPagination.current = pagination.current
  }
}

async function showRecords(record) {
  selected.value = record
  eventPagination.current = 1
  commandPagination.current = 1
  recordsOpen.value = true
  const [eventResult, commandResult] = await Promise.all([
    listSimulatorEvents(record.deviceCode), listSimulatorCommands(record.deviceCode)
  ])
  events.value = eventResult.data || []
  commands.value = commandResult.data || []
}

function formatTime(value) { return value ? new Date(value).toLocaleString() : '—' }

onMounted(() => {
  unmounted = false
  stopRefreshPoll()
  load()
  refreshTimer = setInterval(() => {
    if (!unmounted) load()
  }, 5000)
})
onUnmounted(() => {
  unmounted = true
  stopRefreshPoll()
})
</script>

<style scoped>
.page-heading { display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 16px; }
.page-heading h2 { margin: 0 0 6px; }
.page-heading p { margin: 0; color: #777; }
.demo-card { min-height: 150px; padding: 8px 0; }
.demo-card p { min-height: 38px; color: #777; }
.demo-card small { display: block; margin-top: 8px; color: #999; }
</style>
