<template>
  <div>
    <a-space style="margin-bottom: 16px" wrap>
      <a-button type="primary" @click="submitVisible = true">提交任务</a-button>
      <a-input v-model:value="filterTaskCode" placeholder="任务编号（支持模糊查询）" :maxlength="32" allow-clear style="width: 200px" @pressEnter="onFilterChange" />
      <a-input v-model:value="filterGoalKeyword" placeholder="目标关键字" style="width: 180px" allow-clear
               :maxlength="100" data-testid="goal-keyword" @pressEnter="onFilterChange" />
      <a-select v-model:value="filterStatus" style="width: 160px" placeholder="按状态筛选" allow-clear>
        <a-select-option v-for="s in filterStatusOptions" :key="s.key" :value="s.key">{{ s.label }}</a-select-option>
      </a-select>
      <a-select v-model:value="filterTaskFamily" style="width: 180px" placeholder="按任务族筛选" allow-clear>
        <a-select-option v-for="d in allTaskDefinitions" :key="d.definitionCode" :value="d.definitionCode">{{ d.taskName }}</a-select-option>
      </a-select>
      <a-range-picker v-model:value="filterTimeRange" format="YYYY-MM-DD" value-format="YYYY-MM-DD" />
      <a-button type="primary" :loading="listLoading" @click="onFilterChange">查询</a-button>
      <a-button @click="handleReset">重置</a-button>
    </a-space>

    <a-table :dataSource="list" :columns="columns" :loading="listLoading" rowKey="id" :rowClassName="rowClassName"
             :pagination="pagination" @change="handleTableChange">
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'taskFamily'">
          {{ translateTaskFamilyName(record.taskFamily, allTaskDefinitions) }}
        </template>
        <template v-else-if="column.key === 'status'">
          <a-tag :color="statusTagColor(record.status)">{{ statusLabel(record.status) }}</a-tag>
        </template>
        <template v-else-if="column.key === 'action'">
          <a-space>
            <a @click.stop="$router.push(`/tasks/${record.id}`)">详情</a>
            <a v-if="['PLANNING', 'PENDING_MANUAL'].includes(record.status) && record.missingInfoQuestions?.length"
               @click.stop="openClarify(record)">补充信息</a>
          </a-space>
        </template>
      </template>
    </a-table>

    <a-modal v-model:open="submitVisible" title="提交任务目标" width="780px" :confirmLoading="submitting"
             :okButtonProps="{ disabled: !canSubmit }" @ok="handleSubmit">
      <a-form :model="form" layout="vertical">
        <a-form-item v-if="!isFlightChange" label="任务目标（自然语言，1~500字，必填）">
          <a-textarea ref="taskGoalInputRef" v-model:value="form.taskGoal" :rows="3" :maxlength="500" show-count
                      placeholder="请输入任务目标，也可点击下方地图设施点位快速插入名称并关联坐标" />
          <div v-if="selectedPois.length" class="selected-pois-bar">
            <span class="selected-pois-label">已关联点位与坐标：</span>
            <a-tag v-for="poi in selectedPois" :key="poi.poiCode" color="blue" closable @close="removeSelectedPoi(poi.poiCode)">
              {{ poi.poiName }}（{{ poi.x }}, {{ poi.y }}）
            </a-tag>
            <a-button type="link" size="small" style="padding: 0 4px" @click="selectedPois = []">清空</a-button>
          </div>
          <div class="poi-picker-panel">
            <div class="poi-picker-header">
              <span class="poi-picker-title">当前地图设施点位（点击插入目标文本并自动关联坐标，共 {{ mapPois.length }} 个）</span>
              <a-input v-model:value="poiSearchKeyword" size="small" allow-clear placeholder="搜索点位名称/区域" style="width: 190px" />
            </div>
            <div class="poi-category-bar">
              <a-tag :color="activePoiCategory === 'ALL' ? 'processing' : 'default'"
                     class="poi-cat-tab" @click="activePoiCategory = 'ALL'">
                全部（{{ filteredPois.length }}）
              </a-tag>
              <a-tag v-for="cat in poiCategoryTabs" :key="cat.key"
                     :color="activePoiCategory === cat.key ? 'processing' : 'default'"
                     class="poi-cat-tab" @click="activePoiCategory = cat.key">
                {{ cat.label }}（{{ cat.count }}）
              </a-tag>
            </div>
            <div class="poi-groups-scroll">
              <a-empty v-if="!groupedPois.length" :image-style="{ height: '32px' }" description="未找到匹配的设施点位" />
              <div v-for="group in groupedPois" :key="group.key" class="poi-group-block">
                <div class="poi-group-name">
                  <span class="poi-group-dot" :style="{ backgroundColor: group.color }"></span>
                  {{ group.label }}
                </div>
                <div class="poi-tag-list">
                  <a-tag v-for="poi in group.items" :key="poi.poiCode"
                         class="poi-item-tag"
                         :color="isPoiSelected(poi.poiCode) ? 'blue' : undefined"
                         :title="`${poi.poiName} | 区域：${poi.zone || '—'} | 坐标：(${poi.x}, ${poi.y}) | 编码：${poi.poiCode}`"
                         @click="insertPoiIntoGoal(poi)">
                    <span v-if="isPoiBadgeText(poiIcon(poi))"
                          class="poi-item-badge"
                          :style="{ backgroundColor: group.color }">{{ poiIcon(poi) }}</span>
                    <span v-else class="poi-item-icon">{{ poiIcon(poi) }}</span>
                    <span class="poi-item-name">{{ formatPoiTagLabel(poi) }}</span>
                  </a-tag>
                </div>
              </div>
            </div>
          </div>
        </a-form-item>
        <a-form-item label="任务族（可不选，系统自动判定）">
          <a-select v-model:value="form.taskFamily" allow-clear>
            <a-select-option v-for="d in enabledTaskDefinitions" :key="d.definitionCode" :value="d.definitionCode">{{ d.taskName }}</a-select-option>
          </a-select>
        </a-form-item>
        <template v-if="dynamicFields.length">
          <a-form-item v-for="f in dynamicFields" :key="f.name"
                       :label="`${f.name}（${f.type}${f.required ? '，必填' : '，可选'}${f.range ? '；' + f.range : ''}）`"
                       :validate-status="sceneErrors[f.name] ? 'error' : undefined" :help="sceneErrors[f.name]">
            <a-select v-if="f.type === 'Boolean'" v-model:value="sceneValues[f.name]" allow-clear>
              <a-select-option value="true">是</a-select-option><a-select-option value="false">否</a-select-option>
            </a-select>
            <a-input v-else v-model:value="sceneValues[f.name]" :maxlength="500" />
          </a-form-item>
        </template>
        <template v-if="isFlightChange">
          <a-alert message="请使用虚构或脱敏航班信息；系统将按航延屏、智慧航显和机器人渠道处理。" type="info" show-icon style="margin-bottom: 12px" />
          <a-form-item label="航班号（2~10位，必填）"><a-input v-model:value="flight.flightNumber" :maxlength="10" /></a-form-item>
          <a-form-item label="变更类型（必填）">
            <a-select v-model:value="flight.changeType" placeholder="请选择">
              <a-select-option value="DELAY">延误</a-select-option><a-select-option value="EARLY">提前</a-select-option>
              <a-select-option value="GATE_CHANGE">登机口变更</a-select-option><a-select-option value="CANCEL">取消</a-select-option>
            </a-select>
          </a-form-item>
          <a-form-item label="原计划时间（必填）"><a-date-picker v-model:value="flight.originalTime" show-time style="width: 100%" /></a-form-item>
          <a-form-item v-if="flight.changeType !== 'CANCEL'" :label="`变更后时间${needsNewTime ? '（必填）' : '（可选）'}`">
            <a-date-picker v-model:value="flight.newTime" show-time style="width: 100%" />
          </a-form-item>
          <a-form-item label="原登机口（可选）">
            <a-select v-model:value="flight.originalGate" allow-clear show-search placeholder="请选择预置登机口">
              <a-select-option v-for="gate in presetGates" :key="gate" :value="gate">{{ gate }}</a-select-option>
            </a-select>
          </a-form-item>
          <a-form-item :label="`变更后登机口${flight.changeType === 'GATE_CHANGE' ? '（必填）' : '（可选）'}`">
            <a-select v-model:value="flight.newGate" allow-clear show-search placeholder="请选择预置登机口">
              <a-select-option v-for="gate in presetGates" :key="gate" :value="gate">{{ gate }}</a-select-option>
            </a-select>
          </a-form-item>
          <a-form-item label="变更内容说明（1~200字，必填）"><a-textarea v-model:value="flight.changeDescription" :maxlength="200" show-count /></a-form-item>
        </template>
      </a-form>
    </a-modal>

    <!-- 对应5.4.1：目标理解发现信息缺失时，逐条展示待补充问题与当前补充轮次（第 1/3～3/3 轮）；补充完成前不进入计划生成 -->
    <a-modal v-model:open="clarifyVisible" :title="`补充信息（第 ${clarifyRound}/${clarifyMaxRounds} 轮）`" :confirmLoading="clarifying"
             :okButtonProps="{ disabled: !allQuestionsAnswered }" @ok="handleClarifySubmit"
             @cancel="clarifyTaskId = null">
      <div style="margin-bottom: 12px; display: flex; align-items: center; gap: 8px; flex-wrap: wrap">
        <a-tag color="blue" data-testid="clarify-round-tag">当前补充轮次：第 {{ clarifyRound }} / {{ clarifyMaxRounds }} 轮</a-tag>
        <span style="color: #8c8c8c; font-size: 12px">最多支持 {{ clarifyMaxRounds }} 轮补充，超限后任务将转待人工处理</span>
      </div>
      <p>系统在目标理解中发现以下信息缺失，请逐条补充后重新提交：</p>
      <a-form layout="vertical">
        <a-form-item v-for="(q, idx) in clarifyQuestions" :key="idx" :label="q" :help="clarifyHint(q)">
          <a-select v-if="q === '请补充有效的航班变更类型'" v-model:value="clarifyAnswers[q]" placeholder="请选择变更类型">
            <a-select-option value="DELAY">延误 (DELAY)</a-select-option>
            <a-select-option value="EARLY">提前 (EARLY)</a-select-option>
            <a-select-option value="GATE_CHANGE">登机口变更 (GATE_CHANGE)</a-select-option>
            <a-select-option value="CANCEL">取消 (CANCEL)</a-select-option>
          </a-select>
          <a-date-picker v-else-if="q === '请补充原计划时间' || q === '请补充变更后的航班时间'"
                         v-model:value="clarifyAnswers[q]" show-time value-format="YYYY-MM-DDTHH:mm:ss"
                         style="width: 100%" placeholder="请选择日期时间" />
          <a-auto-complete v-else-if="q === '请补充变更后的登机口'"
                           v-model:value="clarifyAnswers[q]"
                           :options="presetGates.map((g) => ({ value: g }))"
                           placeholder="请选择预置登机口或输入登机口编号" />
          <a-textarea v-else-if="q === '请补充航班变更内容'"
                      v-model:value="clarifyAnswers[q]" :rows="2" :maxlength="200" show-count
                      placeholder="1~200字，例如因天气原因延误30分钟" />
          <a-input v-else v-model:value="clarifyAnswers[q]"
                   :maxlength="q === '请补充航班号' ? 10 : 500"
                   :placeholder="clarifyHint(q) || '请输入补充信息'" />
        </a-form-item>
      </a-form>
      <a-button danger block @click="handleClarifyCancel">放弃并取消任务</a-button>
    </a-modal>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { message } from 'ant-design-vue'
import { listTasks, submitTask, clarifyTask, cancelTask, getMapLayout } from '../../api/task'
import { recentDaysRange, shouldDefaultToToday, buildListParams, formatDateOnly, statusTagColor, rowClassName } from '../../utils/taskListView'
import { formatDateTime } from '../../utils/dateTime'
import { dynamicSceneFields, initialSceneValues, validateSceneValues, buildSceneParams } from '../../utils/sceneParams'
import { DEFAULT_TERMINAL_POIS, POI_CATEGORIES, poiIcon } from '../../utils/terminalMap'
import { resolvePoiDisplayName, translateTaskFamilyName } from '../../constants/taskDisplay'
import { listTaskDefinitions } from '../../api/taskDefinition'

const route = useRoute()
const list = ref([])
const listLoading = ref(false)
const submitVisible = ref(false)
const filterStatus = ref(route.query.status)
const filterTaskCode = ref('')
const filterTaskFamily = ref(undefined)
const filterGoalKeyword = ref(route.query.goalKeyword || '')
// 默认显示过去7天内的所有记录；带条件从总览跳转进来时不叠加，否则会过滤掉要看的历史任务（DEF-S3-006）
// 范围选择器按字符串取值（valueFormat），不引入额外的日期库
const filterTimeRange = ref(shouldDefaultToToday(route.query) ? recentDaysRange(7).map(formatDateOnly) : [])
const form = reactive({ taskGoal: '', taskFamily: undefined })
const taskGoalInputRef = ref(null)
const mapPois = ref([])
const selectedPois = ref([])
const poiSearchKeyword = ref('')
const activePoiCategory = ref('ALL')

async function fetchMapPois() {
  try {
    const resp = await getMapLayout()
    const pois = resp?.data?.pois
    mapPois.value = Array.isArray(pois) && pois.length ? pois : DEFAULT_TERMINAL_POIS
  } catch {
    if (!mapPois.value.length) mapPois.value = DEFAULT_TERMINAL_POIS
  }
}

watch(submitVisible, (open) => {
  if (open) fetchMapPois()
})

const duplicatePoiNames = computed(() => {
  const counts = {}
  for (const p of mapPois.value) {
    const name = String(p?.poiName || '')
    counts[name] = (counts[name] || 0) + 1
  }
  return new Set(Object.entries(counts).filter(([, c]) => c > 1).map(([k]) => k))
})

const POI_BADGE_TEXTS = new Set(POI_CATEGORIES.map((c) => c.badge))

function isPoiBadgeText(icon) {
  return POI_BADGE_TEXTS.has(icon)
}

function formatPoiTagLabel(poi) {
  const name = poi?.poiName || poi?.poiCode || ''
  if (duplicatePoiNames.value.has(name) && poi?.zone) {
    return `${name}·${poi.zone}`
  }
  return name
}

const filteredPois = computed(() => {
  const kw = poiSearchKeyword.value.trim().toLowerCase()
  if (!kw) return mapPois.value
  return mapPois.value.filter((p) =>
    String(p.poiName || '').toLowerCase().includes(kw)
    || String(p.zone || '').toLowerCase().includes(kw)
    || String(p.poiCode || '').toLowerCase().includes(kw)
  )
})

const poiCategoryTabs = computed(() =>
  POI_CATEGORIES.map((cat) => ({
    ...cat,
    count: filteredPois.value.filter((p) => p.category === cat.key).length
  })).filter((cat) => cat.count > 0)
)

const groupedPois = computed(() => {
  const cats = activePoiCategory.value === 'ALL'
    ? POI_CATEGORIES
    : POI_CATEGORIES.filter((c) => c.key === activePoiCategory.value)
  return cats.map((cat) => ({
    ...cat,
    items: filteredPois.value.filter((p) => p.category === cat.key)
  })).filter((g) => g.items.length > 0)
})

function isPoiSelected(poiCode) {
  return selectedPois.value.some((p) => p.poiCode === poiCode)
}

function removeSelectedPoi(poiCode) {
  selectedPois.value = selectedPois.value.filter((p) => p.poiCode !== poiCode)
}

function insertPoiIntoGoal(poi) {
  const insertText = poi.poiName || poi.poiCode
  const current = form.taskGoal || ''
  const textareaEl = taskGoalInputRef.value?.resizableTextArea?.textArea || taskGoalInputRef.value?.$el?.querySelector?.('textarea')
  let nextText
  let nextCursor
  if (textareaEl && typeof textareaEl.selectionStart === 'number') {
    const start = textareaEl.selectionStart
    const end = textareaEl.selectionEnd ?? start
    nextText = (current.slice(0, start) + insertText + current.slice(end)).slice(0, 500)
    nextCursor = Math.min(start + insertText.length, nextText.length)
  } else {
    nextText = (current + insertText).slice(0, 500)
    nextCursor = nextText.length
  }
  form.taskGoal = nextText
  if (!isPoiSelected(poi.poiCode)) {
    selectedPois.value = [
      ...selectedPois.value,
      {
        poiCode: poi.poiCode,
        poiName: poi.poiName,
        category: poi.category,
        zone: poi.zone || '',
        x: Number(poi.x),
        y: Number(poi.y)
      }
    ]
  }
  nextTick(() => {
    if (textareaEl) {
      textareaEl.focus()
      textareaEl.setSelectionRange(nextCursor, nextCursor)
    }
  })
}
const flight = reactive({ flightNumber: '', changeType: undefined, originalTime: null, newTime: null,
  originalGate: undefined, newGate: undefined, changeDescription: '' })
const presetGates = ['GATE_01', 'GATE_02', 'GATE_03', 'GATE_04', 'GATE_05', 'GATE_06', '1号登机口', '2号登机口', '3号登机口', '4号登机口', '5号登机口', '6号登机口']
const isFlightChange = computed(() => form.taskFamily === 'FLIGHT_CHANGE_RESPONSE')
const needsNewTime = computed(() => ['DELAY', 'EARLY'].includes(flight.changeType))
const canSubmit = computed(() => isFlightChange.value
  ? flight.flightNumber.trim().length >= 2 && !!flight.changeType && !!flight.originalTime
    && (!needsNewTime.value || !!flight.newTime)
    && (flight.changeType !== 'GATE_CHANGE' || !!flight.newGate)
    && !!flight.changeDescription.trim()
  : !!form.taskGoal.trim() && form.taskGoal.length <= 500 && sceneCheck.value.ok)

// 任务族下拉数据源改为动态取任务定义（对应5.6.1），提交表单只展示已启用任务族，
// 筛选区仍需展示全部任务族（含已停用）以便查询历史任务
const allTaskDefinitions = ref([])
const enabledTaskDefinitions = computed(() => allTaskDefinitions.value.filter((d) => d.definitionStatus === 'ENABLED'))
// 选中扩展任务定义时，按其声明的场景参数动态渲染输入项并校验必填/类型（DEF-S3-028）
const selectedDefinition = computed(() => allTaskDefinitions.value.find((d) => d.definitionCode === form.taskFamily))
const dynamicFields = computed(() => dynamicSceneFields(selectedDefinition.value))
const sceneValues = reactive({})
const sceneCheck = computed(() => validateSceneValues(dynamicFields.value, sceneValues))
const sceneErrors = computed(() => Object.fromEntries(sceneCheck.value.errors.map((e) => [e.name, e.message])))
watch(dynamicFields, (fields) => {
  Object.keys(sceneValues).forEach((k) => delete sceneValues[k])
  Object.assign(sceneValues, initialSceneValues(fields))
})
async function fetchTaskDefinitions() {
  const resp = await listTaskDefinitions()
  allTaskDefinitions.value = resp.data
}

const statusOptions = [
  { key: 'PLANNING', label: '待规划' }, { key: 'SUPERVISING', label: '监督判定中' },
  { key: 'PENDING_ASSIGNMENT', label: '待分配' }, { key: 'DOWNGRADING', label: '降级执行中' },
  { key: 'EXECUTING', label: '执行中' }, { key: 'COMPLETED', label: '已完成' },
  { key: 'FAILED', label: '失败' }, { key: 'PENDING_MANUAL', label: '待人工处理' },
  { key: 'MANUAL_TERMINATED', label: '已人工终止' }
]
const filterStatusOptions = statusOptions.filter((s) => !['SUPERVISING', 'PENDING_ASSIGNMENT', 'DOWNGRADING'].includes(s.key))

const columns = [
  { title: '任务编号', dataIndex: 'taskCode' },
  { title: '任务目标', dataIndex: 'taskGoal' },
  { title: '任务族', dataIndex: 'taskFamily', key: 'taskFamily' },
  { title: '状态', key: 'status' },
  { title: '创建时间', dataIndex: 'createdAt', customRender: ({ text }) => formatDateTime(text) },
  { title: '操作', key: 'action' }
]

const submitting = ref(false)
const clarifyVisible = ref(false)
const clarifying = ref(false)
const clarifyTaskId = ref(null)
const clarifyQuestions = ref([])
const clarifyRound = ref(1)
const clarifyMaxRounds = ref(3)
const clarifyAnswers = reactive({})

const allQuestionsAnswered = computed(() =>
  clarifyQuestions.value.length > 0 && clarifyQuestions.value.every((q) => String(clarifyAnswers[q] ?? '').trim())
)

function clarifyHint(q) {
  const hints = {
    '请补充航班号': '填写规则：2~10位字符（字母或数字，例如 CA1234）',
    '请补充有效的航班变更类型': '填写规则：请选择 延误 / 提前 / 登机口变更 / 取消',
    '请补充原计划时间': '填写规则：日期时间，格式 YYYY-MM-DDTHH:mm:ss',
    '请补充变更后的航班时间': '填写规则：日期时间，格式 YYYY-MM-DDTHH:mm:ss',
    '请补充变更后的登机口': '填写规则：可从预置登机口选择或输入登机口编号（如 GATE_04）',
    '请补充航班变更内容': '填写规则：1~200字，简述变更原因或具体变更说明',
    '请补充协助类型（如轮椅、视障或听障陪同）': '填写规则：如 轮椅协助、视障陪同、听障陪同',
    '请补充行李当前所在位置': '填写规则：如 值机西区、MEASURE_WEST、ENTRANCE_02'
  }
  return hints[q] || undefined
}

function statusLabel(status) {
  return statusOptions.find((s) => s.key === status)?.label || status
}

const pagination = reactive({
  current: 1,
  pageSize: 20,
  total: 0,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (total) => `共 ${total} 条`
})

function handleTableChange(pag) {
  pagination.current = pag.current
  pagination.pageSize = pag.pageSize || pagination.pageSize
  fetchList()
}

function onFilterChange() {
  pagination.current = 1
  fetchList()
}

function handleReset() {
  filterTaskCode.value = ''
  filterGoalKeyword.value = ''
  filterStatus.value = undefined
  filterTaskFamily.value = undefined
  filterTimeRange.value = recentDaysRange(7).map(formatDateOnly)
  pagination.current = 1
  fetchList()
}

async function fetchList() {
  listLoading.value = true
  try {
    const params = buildListParams({
      status: filterStatus.value,
      taskCode: filterTaskCode.value,
      taskFamily: filterTaskFamily.value,
      goalKeyword: filterGoalKeyword.value,
      range: filterTimeRange.value,
      page: pagination.current,
      size: pagination.pageSize
    })
    const resp = await listTasks(params)
    list.value = resp.data.content || resp.data
    pagination.total = resp.data.totalElements ?? resp.data.total ?? (Array.isArray(resp.data) ? resp.data.length : 0)
  } finally {
    listLoading.value = false
  }
}

async function handleSubmit() {
  if (!canSubmit.value) return
  submitting.value = true
  try {
    const payload = isFlightChange.value ? flightPayload() : { taskGoal: form.taskGoal, taskFamily: form.taskFamily }
    if (!isFlightChange.value) {
      const mergedScene = dynamicFields.value.length ? buildSceneParams(dynamicFields.value, sceneValues) : {}
      if (selectedPois.value.length) {
        mergedScene.selectedPois = selectedPois.value.map((p) => ({
          poiCode: p.poiCode,
          poiName: p.poiName,
          zone: p.zone,
          x: p.x,
          y: p.y
        }))
      }
      if (Object.keys(mergedScene).length) {
        payload.sceneParams = mergedScene
      }
    }
    const resp = await submitTask(payload)
    message.success('任务已提交')
    closeSubmitModalAndRefresh()
    // 提交后立即触发目标理解；若信息不完整，直接引导补充，避免运行操作员再翻列表查找
    if (resp.data.status === 'PLANNING' && resp.data.missingInfoQuestions?.length) {
      openClarify(resp.data)
    }
  } catch (e) {
    // 4111（无在线设备代理）时任务未创建，保留弹窗以便修改后重试；
    // 其余业务异常（如4113目标理解超时、4112任务族无关）任务实例已按业务规则强制创建
    // （对应5.4.1后置条件），需关闭弹窗并刷新列表，否则运行操作员看不到已生成的任务
    if (![4111, 3000, 3001].includes(e.response?.data?.code)) {
      closeSubmitModalAndRefresh()
    }
  } finally {
    submitting.value = false
  }
}

function flightPayload() {
  const changeLabels = { DELAY: '延误', EARLY: '提前', GATE_CHANGE: '登机口变更', CANCEL: '取消' }
  const sceneParams = {
    eventSource: 'MANUAL_FORM', flightNumber: flight.flightNumber.trim(), changeType: flight.changeType,
    originalTime: flight.originalTime.format('YYYY-MM-DDTHH:mm:ss'),
    changeDescription: flight.changeDescription.trim(),
    updateType: flight.changeType, updateContent: flight.changeDescription.trim(), displayDuration: 60
  }
  if (flight.newTime && flight.changeType !== 'CANCEL') sceneParams.newTime = flight.newTime.format('YYYY-MM-DDTHH:mm:ss')
  if (flight.originalGate) sceneParams.originalGate = flight.originalGate
  if (flight.newGate) {
    sceneParams.newGate = flight.newGate
    sceneParams.targetLocation = flight.newGate
  }
  const originalGateLabel = sceneParams.originalGate ? resolvePoiDisplayName(sceneParams.originalGate, mapPois.value) : ''
  const newGateLabel = sceneParams.newGate ? resolvePoiDisplayName(sceneParams.newGate, mapPois.value) : ''
  const goal = `请处理虚构航班${sceneParams.flightNumber}的${changeLabels[flight.changeType]}事件：${sceneParams.changeDescription}。原计划时间${sceneParams.originalTime}${sceneParams.newTime ? `，变更后时间${sceneParams.newTime}` : ''}${originalGateLabel ? `，原登机口${originalGateLabel}` : ''}${newGateLabel ? `，新登机口${newGateLabel}` : ''}。请由航延屏发布、智慧航显提示，并由机器人现场通知或引导。`
  return { taskFamily: 'FLIGHT_CHANGE_RESPONSE', taskGoal: goal.slice(0, 500), sceneParams }
}

function closeSubmitModalAndRefresh() {
  submitVisible.value = false
  form.taskGoal = ''
  form.taskFamily = undefined
  selectedPois.value = []
  poiSearchKeyword.value = ''
  activePoiCategory.value = 'ALL'
  Object.keys(sceneValues).forEach((k) => delete sceneValues[k])
  Object.assign(flight, { flightNumber: '', changeType: undefined, originalTime: null, newTime: null,
    originalGate: undefined, newGate: undefined, changeDescription: '' })
  pagination.current = 1
  fetchList()
}

function openClarify(task) {
  clarifyTaskId.value = task.id
  clarifyQuestions.value = task.missingInfoQuestions || []
  const maxRounds = Number(task.maxClarificationRounds) || 3
  clarifyMaxRounds.value = maxRounds
  if (Number.isInteger(task.clarificationRound) && task.clarificationRound > 0) {
    clarifyRound.value = Math.min(maxRounds, task.clarificationRound)
  } else {
    const saved = task.sceneParams?.clarificationAnswers
    const done = Array.isArray(saved) ? saved.length : (saved && typeof saved === 'object' ? 1 : 0)
    clarifyRound.value = Math.min(maxRounds, done + 1)
  }
  Object.keys(clarifyAnswers).forEach((key) => { delete clarifyAnswers[key] })
  clarifyQuestions.value.forEach((q) => { clarifyAnswers[q] = '' })
  clarifyVisible.value = true
}

async function handleClarifySubmit() {
  clarifying.value = true
  try {
    const resp = await clarifyTask(clarifyTaskId.value,
      Object.fromEntries(clarifyQuestions.value.map(q => [q, String(clarifyAnswers[q] ?? '').trim()])))
    if (resp.data.status === 'PLANNING' && resp.data.missingInfoQuestions?.length) {
      // 补充后目标理解仍发现缺失，展示最新的待补充问题，直至信息完整（对应5.4.1业务规则）
      message.warning('信息仍不完整，请继续补充')
      openClarify(resp.data)
    } else if (resp.data.status === 'PENDING_MANUAL') {
      message.warning('三轮补充后信息仍不完整，任务已转待人工处理')
      clarifyVisible.value = false
      clarifyTaskId.value = null
    } else {
      message.success('信息已补充，任务进入规划流程')
      clarifyVisible.value = false
      clarifyTaskId.value = null
    }
    fetchList()
  } finally {
    clarifying.value = false
  }
}

async function handleClarifyCancel() {
  await cancelTask(clarifyTaskId.value, '运行操作员在补充信息阶段放弃任务')
  message.success('任务已取消')
  clarifyVisible.value = false
  clarifyTaskId.value = null
  fetchList()
}

onMounted(() => {
  fetchList()
  fetchTaskDefinitions()
  fetchMapPois()
})
</script>

<style scoped>
/* 待人工任务整行底色 + 左侧色条：颜色之外还有状态文字和标签，色弱用户不只靠颜色区分（DEF-S3-060） */
:deep(.row-pending-manual > td) {
  background: #fff7e6;
}
:deep(.row-pending-manual > td:first-child) {
  box-shadow: inset 4px 0 0 #fa8c16;
}
.selected-pois-bar {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}
.selected-pois-label {
  font-size: 12px;
  color: #595959;
}
.poi-picker-panel {
  margin-top: 10px;
  padding: 10px 12px;
  background: #fafafa;
  border: 1px solid #f0f0f0;
  border-radius: 6px;
}
.poi-picker-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}
.poi-picker-title {
  font-size: 12px;
  font-weight: 500;
  color: #262626;
}
.poi-category-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-bottom: 8px;
}
.poi-cat-tab {
  cursor: pointer;
  user-select: none;
  margin-right: 0;
}
.poi-groups-scroll {
  max-height: 210px;
  overflow-y: auto;
  padding-right: 4px;
}
.poi-group-block {
  margin-bottom: 8px;
}
.poi-group-block:last-child {
  margin-bottom: 0;
}
.poi-group-name {
  font-size: 12px;
  font-weight: 500;
  color: #595959;
  margin-bottom: 4px;
  display: flex;
  align-items: center;
  gap: 6px;
}
.poi-group-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: inline-block;
}
.poi-tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.poi-item-tag {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
  user-select: none;
  margin-right: 0;
  transition: all 0.15s;
}
.poi-item-icon {
  font-size: 13px;
  line-height: 1;
  flex-shrink: 0;
}
.poi-item-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  font-size: 10px;
  font-weight: 600;
  line-height: 1;
  color: #fff;
  flex-shrink: 0;
}
.poi-item-tag:hover {
  border-color: #1677ff;
  color: #1677ff;
}
</style>
