<template>
  <div>
    <a-space style="margin-bottom: 16px" wrap>
      <a-select v-model:value="filters.deviceTypeCode" style="width: 180px" placeholder="按设备类型筛选" allow-clear>
        <a-select-option v-for="t in deviceTypes" :key="t.value" :value="t.value">{{ t.label }}</a-select-option>
      </a-select>
      <a-select v-model:value="filters.onlineStatus" style="width: 140px" placeholder="按在线状态筛选" allow-clear>
        <a-select-option value="ONLINE">在线</a-select-option>
        <a-select-option value="OFFLINE">离线</a-select-option>
      </a-select>
      <a-input v-model:value="filters.keyword" placeholder="按名称/编码检索" style="width: 200px" allow-clear @pressEnter="handleSearch" />
      <a-button type="primary" @click="handleSearch">查询</a-button>
      <a-button @click="handleReset">重置</a-button>
      <a-button type="primary" @click="openCreate">新增设备</a-button>
      <a-popconfirm
        title="将为所有空闲托管仿真体自动重签发令牌并重启同步接入（执行中任务设备自动跳过），确认继续？"
        @confirm="handleSyncSimulatorTokens"
      >
        <a-button :loading="syncingTokens">一键同步仿真令牌</a-button>
      </a-popconfirm>
    </a-space>

    <a-table :dataSource="list" :columns="columns" rowKey="id" :pagination="pagination" @change="handleTableChange">
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'deviceTypeCode'">
          {{ deviceTypeLabel(record.deviceTypeCode) }}
        </template>
        <template v-else-if="column.key === 'isSimulator'">
          <a-tag :color="record.isSimulator ? 'blue' : 'default'">{{ record.isSimulator ? '仿真体' : '真实设备' }}</a-tag>
        </template>
        <template v-else-if="column.key === 'connectionTestStatus'">
          <a-tag :color="{ PASSED: 'green', FAILED: 'red', UNTESTED: 'default' }[record.connectionTestStatus]">
            {{ { PASSED: '通过', FAILED: '失败', UNTESTED: '未测试' }[record.connectionTestStatus] }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'agentStatus'">
          {{ { ENABLED: '启用', DISABLED: '停用', ARCHIVED: '归档' }[record.agentStatus] || '无代理' }}
        </template>
        <template v-else-if="column.key === 'onboardingStatus'">
          <a-tag :color="{ READY: 'green', FAILED: 'red', MANUAL: 'default' }[record.onboardingStatus] || 'blue'">
            {{ onboardingLabel(record.onboardingStatus) }}
          </a-tag>
          <div v-if="record.onboardingMessage" style="max-width: 220px; font-size: 12px">{{ record.onboardingMessage }}</div>
        </template>
        <template v-else-if="column.key === 'onlineStatus'">
          <a-badge :status="record.onlineStatus === 'ONLINE' ? 'success' : 'default'" :text="record.onlineStatus === 'ONLINE' ? '在线' : '离线'" />
        </template>
        <template v-else-if="column.key === 'deviceStatus'">
          <a-tag :color="record.deviceStatus === 'ACTIVE' ? 'green' : 'default'">
            {{ record.deviceStatus === 'ACTIVE' ? '启用' : '停用' }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'action'">
          <a-space wrap>
            <a-button size="small" @click="openEdit(record)">编辑</a-button>
            <a-button size="small" @click="$router.push(`/devices/${record.deviceCode}/capabilities`)">能力管理</a-button>
            <a-button size="small" @click="handleTestConnection(record)">连接测试</a-button>
            <a-button v-if="record.isSimulator" size="small" :disabled="isOnboarding(record) || record.deviceStatus !== 'ACTIVE'" @click="handleRetryOnboarding(record)">重试自动接入</a-button>
            <a-popconfirm title="轮换后旧令牌立即失效；仿真体会自动重启接入，确认继续？" @confirm="handleRotateToken(record)">
              <a-button size="small" :disabled="isOnboarding(record) || record.deviceStatus !== 'ACTIVE'">访问令牌</a-button>
            </a-popconfirm>
            <a-button
              size="small" type="primary"
              :disabled="record.connectionTestStatus !== 'PASSED' || record.deviceStatus !== 'ACTIVE'"
              @click="handleCreateAgent(record)"
            >
              创建启用代理
            </a-button>
            <a-popconfirm
              :title="statusToggleConfirmTitle(record)"
              @confirm="handleToggleStatus(record)"
            >
              <a-button size="small" :danger="record.deviceStatus === 'ACTIVE'">{{ record.deviceStatus === 'ACTIVE' ? '停用' : '启用' }}</a-button>
            </a-popconfirm>
            <a-popconfirm title="删除后不可恢复，确认删除该设备？" @confirm="handleDelete(record)">
              <a-button size="small" danger>删除</a-button>
            </a-popconfirm>
          </a-space>
        </template>
      </template>
    </a-table>

    <a-modal
      v-model:open="formVisible"
      :title="isEdit ? '编辑设备' : '新增设备'"
      @ok="handleSubmit"
      :confirmLoading="submitLoading"
      width="600px"
      :style="{ top: '24px', maxWidth: 'calc(100vw - 32px)' }"
      :bodyStyle="{ maxHeight: 'calc(100vh - 180px)', overflowY: 'auto' }"
    >
      <a-form ref="formRef" :model="form" :rules="formRules" layout="vertical">
        <a-alert v-if="!isEdit && form.isSimulator" type="info" show-icon message="保存后自动生成令牌、启动仿真体并连接代理。接入地址和凭据标识留空可自动配置。" style="margin-bottom: 16px" />
        <a-form-item label="设备编码" name="deviceCode">
          <a-input v-model:value="form.deviceCode" :disabled="isEdit" maxlength="32" placeholder="1~32位，仅字母/数字/下划线/短横线" />
        </a-form-item>
        <a-form-item label="设备名称" name="deviceName">
          <a-input v-model:value="form.deviceName" maxlength="64" />
        </a-form-item>
        <a-form-item label="设备类型" name="deviceTypeCode">
          <a-select v-model:value="form.deviceTypeCode" :disabled="isEdit || form.isSimulator" placeholder="请选择设备类型">
            <a-select-option v-for="t in deviceTypes" :key="t.value" :value="t.value">{{ t.label }}</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="虚实属性" name="isSimulator" v-if="!isEdit">
          <a-radio-group v-model:value="form.isSimulator" @change="onSimulatorChange">
            <a-radio :value="false">真实设备</a-radio>
            <a-radio :value="true">仿真体</a-radio>
          </a-radio-group>
        </a-form-item>
        <a-form-item
          label="所模拟的设备类型" name="simulatedDeviceType"
          v-if="!isEdit && form.isSimulator"
        >
          <a-select v-model:value="form.simulatedDeviceType" placeholder="仿真体须选择所模拟的设备类型">
            <a-select-option v-for="t in deviceTypes.filter(d => d.value !== 'SIMULATOR')" :key="t.value" :value="t.value">
              {{ t.label }}
            </a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="所属区域" name="areaCode">
          <a-select v-model:value="form.areaCode" placeholder="请选择预置区域" @change="onAreaCodeChange">
            <a-select-option v-for="a in presetAreas" :key="a" :value="a">{{ a }}</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="位置坐标" name="positionY">
          <a-space>
            <a-form-item-rest>
              <a-input-number
                id="form_item_positionX"
                v-model:value="form.positionX"
                placeholder="X (0~2000)"
                :min="0"
                :max="2000"
                style="width: 140px"
              />
            </a-form-item-rest>
            <a-input-number
              id="form_item_positionY"
              v-model:value="form.positionY"
              :placeholder="positionYPlaceholder"
              :min="positionYBounds.min"
              :max="positionYBounds.max"
              style="width: 140px"
            />
          </a-space>
          <div v-if="areaCoordinateHint" style="color: #8c8c8c; font-size: 12px; margin-top: 4px">
            {{ areaCoordinateHint }}
          </div>
        </a-form-item>
        <a-form-item label="接入接口地址" name="accessEndpoint">
          <a-input v-model:value="form.accessEndpoint" :placeholder="!isEdit && form.isSimulator ? '留空自动分配本机仿真端口' : '设备接口地址'" />
        </a-form-item>
        <a-form-item label="接入凭据标识" name="accessCredentialRef">
          <a-input-password v-model:value="form.accessCredentialRef" :placeholder="isEdit ? '留空则不修改（当前：' + form.accessCredentialRefMasked + '）' : form.isSimulator ? '留空自动生成令牌引用' : '凭据标识'" />
        </a-form-item>
        <a-form-item label="状态上报周期（5~60秒）" name="statusReportInterval">
          <a-input-number v-model:value="form.statusReportInterval" :min="5" :max="60" />
        </a-form-item>
        <a-form-item label="备注" name="remark">
          <a-textarea v-model:value="form.remark" maxlength="200" :rows="3" />
        </a-form-item>
      </a-form>
    </a-modal>
    <a-modal v-model:open="tokenVisible" title="设备访问令牌（仅显示本次）" :footer="null" :afterClose="clearToken">
      <a-alert type="warning" show-icon :message="tokenDeviceIsSimulator ? '新令牌已自动下发，仿真体正在重新接入。关闭后不再显示明文。' : '请将新令牌配置到设备进程；关闭后不再显示明文。'" style="margin-bottom: 16px" />
      <a-typography-paragraph :copyable="{ text: issuedToken }" style="overflow-wrap: anywhere">{{ issuedToken }}</a-typography-paragraph>
    </a-modal>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import {
  listDevices, createDevice, updateDevice, testConnection,
  updateDeviceStatus, deleteDevice, createAgent, listPresetAreas,
  retryDeviceOnboarding, rotateDeviceToken, syncSimulatorTokens
} from '../../api/device'
import { DEVICE_TYPES as deviceTypes, deviceTypeLabel } from '../../constants/capability'

const list = ref([])
const filters = reactive({ deviceTypeCode: undefined, onlineStatus: undefined, keyword: '' })
const presetAreas = ref([])
const pagination = reactive({ current: 1, pageSize: 20, total: 0 })

const columns = [
  { title: '设备编码', dataIndex: 'deviceCode' },
  { title: '设备名称', dataIndex: 'deviceName' },
  { title: '设备类型', key: 'deviceTypeCode' },
  { title: '虚实属性', key: 'isSimulator' },
  { title: '所属区域', dataIndex: 'areaCode' },
  { title: '连接测试', key: 'connectionTestStatus' },
  { title: '代理状态', key: 'agentStatus' },
  { title: '在线状态', key: 'onlineStatus' },
  { title: '自动接入', key: 'onboardingStatus' },
  { title: '设备状态', key: 'deviceStatus' },
  { title: '操作', key: 'action', width: 360 }
]

const formVisible = ref(false)
const submitLoading = ref(false)
const syncingTokens = ref(false)
const isEdit = ref(false)
const formRef = ref(null)
const tokenVisible = ref(false)
const issuedToken = ref('')
const tokenDeviceIsSimulator = ref(false)
let refreshTimer
const onboardingLabel = status => ({ MANUAL: '人工接入', PENDING: '等待接入', STARTING: '启动中', CONNECTING: '连接中', BINDING: '绑定中', READY: '接入完成', FAILED: '接入失败' }[status] || '人工接入')
const isOnboarding = record => ['PENDING', 'STARTING', 'CONNECTING', 'BINDING'].includes(record.onboardingStatus)
function clearToken() { issuedToken.value = '' }
const emptyForm = () => ({
  deviceCode: '', deviceName: '', deviceTypeCode: 'SIMULATOR',
  isSimulator: true, simulatedDeviceType: undefined,
  areaCode: undefined, positionX: undefined, positionY: undefined,
  accessEndpoint: '', accessCredentialRef: '', accessCredentialRefMasked: '',
  statusReportInterval: 15, remark: ''
})
const form = reactive(emptyForm())

const HOLDING_ZONE_MAX_Y = 235
const CHECKIN_HALL_MIN_Y = 341

const positionYBounds = computed(() => {
  if (form.areaCode === '隔离区内') return { min: 0, max: HOLDING_ZONE_MAX_Y - 1 }
  if (form.areaCode === '隔离区外') return { min: CHECKIN_HALL_MIN_Y + 1, max: 600 }
  return { min: undefined, max: undefined }
})

const positionYPlaceholder = computed(() => {
  if (form.areaCode === '隔离区内') return 'Y (0~234)'
  if (form.areaCode === '隔离区外') return 'Y (342~600)'
  return 'Y'
})

const areaCoordinateHint = computed(() => {
  if (form.areaCode === '隔离区内') return '隔离区内（候机区）坐标约束：0 ≤ X ≤ 2000，0 ≤ Y < 235'
  if (form.areaCode === '隔离区外') return '隔离区外（值机区）坐标约束：0 ≤ X ≤ 2000，341 < Y ≤ 600'
  return ''
})

function onAreaCodeChange() {
  if (formRef.value) {
    formRef.value.validateFields(['positionY']).catch(() => {})
  }
}

// 字段约束对应5.2.1界面元素与附录B 6.3.1节
const formRules = {
  deviceCode: [
    { required: true, message: '请输入设备编码' },
    { pattern: /^[A-Za-z0-9_-]{1,32}$/, message: '仅允许字母、数字、下划线和短横线，长度1~32位' }
  ],
  deviceName: [{ required: true, message: '请输入设备名称' }, { max: 64, message: '最长64位' }],
  deviceTypeCode: [{ required: true, message: '请选择设备类型' }],
  areaCode: [{ required: true, message: '请选择所属区域' }],
  positionY: [{
    validator: (_, value) => {
      if (form.areaCode !== '隔离区内' && form.areaCode !== '隔离区外') return Promise.resolve()
      if (form.positionX !== undefined && form.positionX !== null && (form.positionX < 0 || form.positionX > 2000)) {
        return Promise.reject('设备物理坐标 X 须位于 0~2000 范围内')
      }
      if (value === undefined || value === null || value === '') return Promise.resolve()
      if (form.areaCode === '隔离区内' && (value < 0 || value >= HOLDING_ZONE_MAX_Y)) {
        return Promise.reject(`所属区域为「隔离区内」时，Y 须满足 0 ≤ Y < ${HOLDING_ZONE_MAX_Y}`)
      }
      if (form.areaCode === '隔离区外' && (value <= CHECKIN_HALL_MIN_Y || value > 600)) {
        return Promise.reject(`所属区域为「隔离区外」时，Y 须满足 ${CHECKIN_HALL_MIN_Y} < Y ≤ 600`)
      }
      return Promise.resolve()
    }
  }],
  accessEndpoint: [{ validator: (_, value) => (!isEdit.value && form.isSimulator) || value?.trim() ? Promise.resolve() : Promise.reject('请输入接入接口地址') }],
  statusReportInterval: [{ required: true, message: '请输入状态上报周期' }]
}
// 新增时凭据标识必填，编辑时留空表示不修改（对应5.2.1业务规则8），故不在formRules中做静态required校验


async function fetchList() {
  const resp = await listDevices({
    deviceTypeCode: filters.deviceTypeCode, onlineStatus: filters.onlineStatus, keyword: filters.keyword,
    page: pagination.current, size: pagination.pageSize
  })
  if (unmounted) return
  list.value = resp.data.content
  pagination.total = resp.data.totalElements
}

function handleSearch() {
  pagination.current = 1
  fetchList()
}

function handleReset() {
  filters.deviceTypeCode = undefined
  filters.onlineStatus = undefined
  filters.keyword = ''
  pagination.current = 1
  fetchList()
}

function handleTableChange(pag) {
  pagination.current = pag.current
  pagination.pageSize = pag.pageSize || pagination.pageSize
  fetchList()
}

function openCreate() {
  isEdit.value = false
  Object.assign(form, emptyForm())
  formVisible.value = true
}

function openEdit(record) {
  isEdit.value = true
  Object.assign(form, {
    deviceCode: record.deviceCode, deviceName: record.deviceName, deviceTypeCode: record.deviceTypeCode,
    isSimulator: record.isSimulator, simulatedDeviceType: record.simulatedDeviceType,
    areaCode: record.areaCode, positionX: record.positionX, positionY: record.positionY,
    accessEndpoint: record.accessEndpoint, accessCredentialRef: '',
    accessCredentialRefMasked: record.accessCredentialRefMasked,
    statusReportInterval: record.statusReportInterval, remark: record.remark
  })
  formVisible.value = true
}

function buildUpdatePayload(f) {
  const payload = {
    deviceName: f.deviceName, areaCode: f.areaCode, positionX: f.positionX, positionY: f.positionY,
    accessEndpoint: f.accessEndpoint, statusReportInterval: f.statusReportInterval, remark: f.remark
  }
  if (f.accessCredentialRef) payload.accessCredentialRef = f.accessCredentialRef
  return payload
}

async function handleSubmit() {
  try {
    await formRef.value.validate()
  } catch {
    return
  }
  if (!isEdit.value && !form.isSimulator && !form.accessCredentialRef) {
    message.warning('请输入接入凭据标识')
    return
  }
  if (!isEdit.value && form.isSimulator && !form.simulatedDeviceType) {
    message.warning('仿真体须选择所模拟的设备类型')
    return
  }
  if (form.positionX === undefined || form.positionY === undefined) {
    message.warning('请输入位置坐标')
    return
  }
  submitLoading.value = true
  try {
    if (isEdit.value) {
      // 出于安全考虑系统不回显凭据原值（5.2.1业务规则8），编辑时留空表示不修改凭据，
      // 只有确实需要更换凭据时才填写
      // 仅发送UpdateDeviceRequest允许的字段：deviceCode/类型/虚实/掩码等只读字段不可上送，
      // 否则后端因未知属性无法解析请求体（DEF-S3-078）。凭据留空即不修改，掩码值不上送。
      await updateDevice(form.deviceCode, buildUpdatePayload(form))
    } else {
      // CreateDeviceRequest 不包含 accessCredentialRefMasked；该字段仅用于编辑时展示
      // 已保存凭据的掩码，不能随新增请求一并提交，否则后端会按未知属性拒绝请求。
      await createDevice({
        deviceCode: form.deviceCode,
        deviceName: form.deviceName,
        deviceTypeCode: form.deviceTypeCode,
        isSimulator: form.isSimulator,
        simulatedDeviceType: form.simulatedDeviceType,
        areaCode: form.areaCode,
        positionX: form.positionX,
        positionY: form.positionY,
        accessEndpoint: form.accessEndpoint,
        accessCredentialRef: form.accessCredentialRef,
        statusReportInterval: form.statusReportInterval,
        remark: form.remark
      })
    }
    message.success(isEdit.value ? '设备已更新' : form.isSimulator ? '设备已创建，正在自动接入，请查看接入状态' : '设备已创建并生成访问令牌')
    formVisible.value = false
    fetchList()
  } finally {
    submitLoading.value = false
  }
}

async function handleTestConnection(record) {
  const resp = await testConnection(record.deviceCode)
  if (resp.data.result === 'PASSED') {
    message.success(`连接测试通过（耗时${resp.data.durationMs}ms）`)
  } else {
    message.error(`连接测试失败（耗时${resp.data.durationMs}ms）：` + (resp.data.failReason || '未知原因'))
  }
  fetchList()
}

async function handleCreateAgent(record) {
  await createAgent(record.deviceCode)
  message.success('设备代理创建成功')
  fetchList()
}

async function handleRetryOnboarding(record) {
  await retryDeviceOnboarding(record.deviceCode)
  message.success('已开始自动接入')
  await fetchList()
}

async function handleRotateToken(record) {
  const resp = await rotateDeviceToken(record.deviceCode)
  issuedToken.value = resp.data.accessToken
  tokenDeviceIsSimulator.value = record.isSimulator
  tokenVisible.value = true
  await fetchList()
}

async function handleSyncSimulatorTokens() {
  syncingTokens.value = true
  try {
    const resp = await syncSimulatorTokens({ reissueTokens: true, skipAlive: false })
    const summary = resp.data || {}
    message.success(
      `仿真令牌同步已触发：共 ${summary.total ?? 0} 台，已下发 ${summary.queued ?? 0} 台（重签发 ${summary.reissued ?? 0} 台），跳过 ${summary.skipped ?? 0} 台`
    )
    await fetchList()
  } finally {
    syncingTokens.value = false
  }
}

function statusToggleConfirmTitle(record) {
  if (record.deviceStatus === 'ACTIVE') {
    return record.isSimulator
      ? '停用仿真体将停止其托管仿真进程并同步停用代理，确认停用？'
      : '停用设备将同步停用其代理，确认停用？'
  }
  return record.isSimulator
    ? '启用仿真体将自动启动仿真进程、执行连接验证并恢复代理，确认启用？'
    : '确认启用该设备？（启用前须连接测试通过）'
}

async function handleToggleStatus(record) {
  const newStatus = record.deviceStatus === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'
  await updateDeviceStatus(record.deviceCode, newStatus)
  if (newStatus === 'ACTIVE') {
    message.success(record.isSimulator ? '设备已启用，正在自动启动仿真体并验证连接，请查看接入状态' : '设备已启用')
  } else {
    message.success('设备已停用')
  }
  fetchList()
}

async function handleDelete(record) {
  await deleteDevice(record.deviceCode)
  message.success('设备已删除')
  fetchList()
}

function onSimulatorChange() {
  form.deviceTypeCode = form.isSimulator ? 'SIMULATOR' : undefined
  form.simulatedDeviceType = undefined
}

let unmounted = false
let listPolling = false
function stopRefreshPoll() {
  if (refreshTimer) {
    clearInterval(refreshTimer)
    refreshTimer = null
  }
}

onMounted(async () => {
  unmounted = false
  stopRefreshPoll()
  fetchList().catch((err) => {
    const status = err?.response?.status
    if (status === 401 || status === 403) stopRefreshPoll()
  })
  refreshTimer = setInterval(async () => {
    if (unmounted || listPolling || !list.value.some(isOnboarding)) return
    listPolling = true
    try {
      await fetchList()
    } catch (err) {
      const status = err?.response?.status
      if (status === 401 || status === 403) stopRefreshPoll()
    } finally {
      listPolling = false
    }
  }, 2000)
  try {
    const res = await listPresetAreas()
    if (!unmounted) presetAreas.value = res.data || []
  } catch (err) {
    const status = err?.response?.status
    if (status === 401 || status === 403) stopRefreshPoll()
  }
})

onUnmounted(() => {
  unmounted = true
  stopRefreshPoll()
  clearToken()
})
</script>
