import { DEFAULT_TERMINAL_POIS, resolveLocation, translateTaskFamily } from '../utils/terminalMap'

// 事件时间线：操作/事件类型中文映射
export const EVENT_TYPE_LABELS = {
  // 提交与目标理解
  GOAL_SUBMITTED: '提交任务目标',
  MEASUREMENT_RECORDED: '记录行李测量事件',
  GOAL_CLARIFIED: '补充目标信息',
  TASK_GOAL_UPDATED: '修改任务目标',
  GOAL_UNDERSTANDING_FAILED: '目标理解失败',
  // 规划与校验
  CONTEXT_SNAPSHOT_GENERATED: '生成规划上下文快照',
  PLAN_GENERATED: '生成候选计划',
  PLAN_VALIDATED: '计划校验完成',
  SUPERVISION_JUDGED: '监督风险判定',
  FORCE_BYPASS_INTERCEPTED: '拦截违规绕过操作',
  // 降级与重规划
  BASELINE_DOWNGRADED: '降级至基线模板',
  BASELINE_SWITCH_REQUESTED: '请求切换基线执行',
  BASELINE_INPUT_BOUND: '绑定基线输入参数',
  BASELINE_INPUT_DEFAULTED: '使用基线默认输入参数',
  REPLANNING_TRIGGERED: '触发局部重规划',
  PLAN_CONTINUATION_JUDGED: '计划续行判定',
  REPLAN_SUCCEEDED: '局部重规划成功',
  REPLAN_FAILED: '局部重规划失败',
  REPLAN_DUPLICATE_IGNORED: '忽略重复重规划请求',
  // 分配与派发
  AGENT_ASSIGNMENT_REQUESTED: '请求分派设备',
  AGENT_ASSIGNED: '已分派执行设备',
  AGENT_REJECTED: '设备拒绝承接',
  AGENT_ASSIGNMENT_CONFLICTED: '设备分派冲突',
  STEP_ASSIGNMENT_FAILED: '步骤设备分派失败',
  STEP_DISPATCHED: '下发步骤指令',
  STEP_RETRY_DISPATCHED: '重试下发步骤指令',
  // 反馈与完成
  EXECUTION_FEEDBACK_RECEIVED: '收到设备执行反馈',
  STEP_COMPLETED: '步骤执行完成',
  TASK_COMPLETED: '任务执行完成',
  // 异常与处置
  EXCEPTION_DETECTED: '检测到执行异常',
  EXCEPTION_RECOVERED: '执行异常已恢复',
  EXCEPTION_RECOVERY_FAILED: '执行异常恢复失败',
  STEP_FAILED: '步骤执行失败',
  STEP_TIMEOUT_DETECTED: '检测到步骤执行超时',
  TASK_FAILED: '任务执行失败',
  TASK_PENDING_MANUAL: '任务转待人工处理',
  TASK_MANUAL_REQUIRED: '需要人工介入处置',
  TASK_MANUAL_ACTION_FAILED: '人工处置操作失败',
  COMMAND_DISPATCH_BLOCKED: '业务指令下发被拦截',
  DEVICE_COMMAND_SEND_FAILED: '设备指令发送失败',
  // 终止与取消
  MANUAL_TERMINATED: '人工终止任务',
  TASK_TERMINATED: '任务已终止',
  TASK_CANCEL_REQUESTED: '下发取消任务指令',
  TASK_CANCEL_CONFIRMED_IDLE: '设备确认空闲并取消',
  TASK_CANCEL_DELIVERY_FAILED: '取消指令送达失败',
  TASK_CANCEL_CONFIRMATION_TIMEOUT: '取消确认超时',
  // 设备与其它
  DRY_RUN_STARTED: '启动基线模板演练',
  FLIGHT_CHANNEL_UNCOVERED: '航班变更渠道未覆盖',
  ESCORT_UNCOVERED: '陪同服务渠道未覆盖',
  GUIDANCE_UNCOVERED: '空间引导渠道未覆盖',
  AGENT_OFFLINE_DETECTED: '检测到设备离线',
  AGENT_ONLINE_RECOVERED: '设备恢复在线',
  UNRELATED_AGENT_OFFLINE_JUDGED: '判定无关设备离线',
  STATUS_REPORT_FORMAT_INVALID: '状态上报格式非法',
  AGENT_STALE_TASK_REFERENCE_CLEARED: '清理设备过期任务引用',
  LATE_TASK_RESPONSE_IGNORED: '忽略延迟任务响应',
  LATE_EXECUTION_FEEDBACK_IGNORED: '忽略延迟执行反馈',
  STALE_EXECUTION_FEEDBACK_IGNORED: '忽略过期执行反馈'
}

// 事件时间线：原因码中文映射
export const EVENT_REASON_LABELS = {
  // 正常流转原因码（EventReasonCodes.java）
  NORMAL_EVENT: '正常事件',
  NORMAL_GOAL_SUBMITTED: '正常提交任务目标',
  NORMAL_MEASUREMENT_RECORDED: '正常记录行李测量事件',
  NORMAL_GOAL_CLARIFIED: '目标信息补充完成',
  NORMAL_TASK_GOAL_UPDATED: '任务目标已更新',
  NORMAL_CONTEXT_BUILT: '规划上下文构建完成',
  NORMAL_PLAN_GENERATED: '候选计划生成完成',
  NORMAL_PLAN_VALIDATED: '计划校验通过',
  NORMAL_SUPERVISION_JUDGED: '监督风险判定完成',
  NORMAL_BASELINE_DOWNGRADED: '已切换至基线模板执行',
  NORMAL_BASELINE_SWITCH_REQUESTED: '操作员请求转基线执行',
  NORMAL_REPLANNING_TRIGGERED: '已触发局部重规划',
  NORMAL_PLAN_CONTINUATION_JUDGED: '计划续行判定完成',
  NORMAL_REPLAN_SUCCEEDED: '局部重规划成功',
  NORMAL_ASSIGNMENT_REQUESTED: '已发起设备分派请求',
  NORMAL_AGENT_ASSIGNED: '设备承接并分派成功',
  NORMAL_STEP_DISPATCHED: '步骤指令下发成功',
  NORMAL_STEP_RETRY_DISPATCHED: '步骤指令重试下发成功',
  NORMAL_FEEDBACK_RECEIVED: '收到设备执行反馈',
  NORMAL_STEP_COMPLETED: '步骤正常完成',
  NORMAL_TASK_COMPLETED: '任务正常完成',
  NORMAL_EXCEPTION_RECOVERED: '异常已恢复继续执行',
  NORMAL_MANUAL_TERMINATED: '操作员正常终止任务',
  NORMAL_TASK_TERMINATED: '任务已正常终止',
  NORMAL_CANCEL_REQUESTED: '已下发取消任务指令',
  NORMAL_CANCEL_CONFIRMED_IDLE: '设备确认恢复空闲',
  NORMAL_DRY_RUN_STARTED: '基线模板演练已启动',
  // 告警原因码
  WARN_FLIGHT_CHANNEL_UNCOVERED: '部分航班变更发布渠道未覆盖',
  WARN_ESCORT_UNCOVERED: '陪同服务渠道未覆盖',
  WARN_GUIDANCE_UNCOVERED: '空间引导渠道未覆盖',
  WARN_LOCATION_DEFAULTED: '目标点位未显式指定，已使用默认点位',
  WARN_LATE_RESPONSE_IGNORED: '已忽略超时到达的设备响应',
  WARN_LATE_FEEDBACK_IGNORED: '已忽略延迟到达的执行反馈',
  WARN_STALE_FEEDBACK_IGNORED: '已忽略过期的历史执行反馈',
  // 业务与信息状态码
  DEVICE_SUCCESS: '设备执行成功',
  BAGGAGE_WITHIN_LIMIT: '行李尺寸与重量均在正常限额内',
  MEASUREMENT_EVENT: '行李测量事件触发',
  MEASUREMENT_EVENT_REUSED: '已直接复用登记的测量事件',
  INFO_INCOMPLETE: '任务关键信息不完整，需补充',
  INFO_CHECK_OVERRIDE: '信息完整度校验已覆写通过',
  GENERAL_SERVICE_PLAN_RETRY: '通用任务候选计划纠偏重试',
  MANUAL_MARK_FAILED: '操作员人工置为失败',
  NO_ONLINE_IDLE_CANDIDATE: '当前无在线空闲可用设备',
  ESCORT_CHANNEL_UNAVAILABLE: '移动服务机器人渠道不可用',
  FLIGHT_CHANNEL_UNAVAILABLE: '航班变更发布渠道不可用',
  RULE_RESOURCE_CRITICAL: '可用备用设备不足（低于安全阈值）',
  RULE_ESCORT_SPECIAL_PASSENGER: '命中特殊旅客机器人陪同保护规则',
  ARRIVED: '已抵达目标地点',
  DEVICE_API_ERROR: '设备通信接口异常',
  // 错误原因码
  ERR_FORCE_BYPASS_INTERCEPTED: '违规绕过校验操作已被拦截',
  ERR_FORCE_BYPASS_REJECTED: '违规绕过校验请求被拒绝',
  ERR_REPLAN_FAILED: '局部重规划失败',
  ERR_REPLANNING_MODEL_FAILED: '重规划模型调用失败',
  ERR_REPLAN_RISK_UNDETERMINED: '重规划风险等级无法判定',
  ERR_REPLAN_EXECUTION_FAILED: '重规划执行启动失败',
  ERR_REPLAN_BASELINE_UNAVAILABLE: '重规划无可用基线模板',
  ERR_STEP_QUOTA_EXHAUSTED: '可执行步骤额度已用尽',
  ERR_STEP_LIMIT_EXCEEDED: '候选计划超出步骤数上限',
  ERR_AGENT_ASSIGNMENT_CONFLICTED: '设备分派存在并发冲突',
  ERR_AGENT_ALREADY_BUSY: '目标设备当前正忙',
  ERR_NO_CANDIDATE_AVAILABLE: '无可用在线候选设备',
  ERR_NO_ONLINE_CANDIDATE: '无在线候选设备',
  ERR_ALL_CANDIDATES_REJECTED: '所有候选设备均拒绝承接',
  ERR_STEP_FAILED: '步骤执行失败',
  ERR_EXECUTION_TIMEOUT: '步骤执行超时',
  ERR_STEP_ASSIGNMENT_FAILED: '步骤设备分派失败',
  ERR_EXCEPTION_DETECTED: '检测到执行异常',
  ERR_EXCEPTION_RECOVERY_FAILED: '执行异常自动恢复失败',
  ERR_TASK_FAILED: '任务执行失败',
  ERR_TASK_PENDING_MANUAL: '任务转入待人工处理',
  ERR_TASK_MANUAL_REQUIRED: '需要人工介入处置',
  ERR_MANUAL_ACTION_FAILED: '人工处置操作未通过',
  ERR_GOAL_UNDERSTANDING_FAILED: '目标理解失败',
  ERR_GOAL_UNDERSTANDING_TIMEOUT: '目标理解调用超时',
  ERR_GOAL_UNRELATED: '任务目标与所选任务族不相关',
  ERR_PLANNING_FAILED: '任务规划失败',
  ERR_PLANNING_MODEL_FAILED: '规划模型调用失败',
  ERR_PLANNING_UNEXPECTED: '规划过程发生异常',
  ERR_VALIDATION_FAILED: '候选计划校验未通过',
  ERR_TEMPLATE_VALIDATION_FAILED: '基线模板计划校验未通过',
  ERR_NO_BASELINE_TEMPLATE: '无可用基线模板',
  ERR_CAPABILITY_GAP_ALL_MISSING: '所需设备能力全部缺失',
  ERR_SUPERVISION_UNAVAILABLE: '监督评估服务不可用',
  ERR_LOCATION_UNRESOLVED: '目标点位无法解析为地图标准点位',
  ERR_COMMAND_DISPATCH_BLOCKED: '指令下发被安全策略拦截',
  ERR_MOTION_SAFETY_FIELD: '指令检出运动安全限制字段已被拦截',
  ERR_DEVICE_COMMAND_SEND_FAILED: '向设备发送指令失败',
  ERR_CANCEL_DELIVERY_FAILED: '取消指令送达设备失败',
  ERR_CANCEL_CONFIRMATION_TIMEOUT: '等待设备取消确认超时',
  ERR_AGENT_OFFLINE_UNRELATED: '无关设备离线不影响当前步骤',
  ERR_HEARTBEAT_TIMEOUT: '设备心跳超时离线',
  ERR_CAPABILITY_DISABLED: '步骤所需设备能力已被停用',
  ERR_MEASUREMENT_DATA_INCOMPLETE: '行李测量反馈数据不完整',
  ERR_MEASUREMENT_EVENT_INVALID: '行李测量事件数据无效',
  ERR_FEEDBACK_UNRECOGNIZED: '设备反馈格式无法识别',
  ERR_INVALID_FORMAT: '设备上报数据格式非法',
  ERR_DRY_RUN_CANCELLED: '基线演练已取消',
  ERR_DRY_RUN_STEP_FAILED: '基线演练步骤失败'
}

// 步骤输入参数：常见参数名中文映射
export const INPUT_PARAM_KEY_LABELS = {
  targetLocation: '目标地点',
  origin: '起点',
  destination: '目的地',
  startLocation: '起点位置',
  targetCounter: '办理柜台',
  baggageLocation: '行李位置',
  routePreference: '路线偏好',
  measureMode: '测量模式',
  timeout: '超时时间(秒)',
  alertLevel: '告警级别',
  contentType: '内容类型',
  contentData: '展示内容',
  displayContent: '展示内容',
  displayDuration: '展示时长(秒)',
  notificationType: '通知方式',
  notificationContent: '通知内容',
  notifyContent: '通知内容',
  repeatCount: '播报次数',
  escortMode: '陪同模式',
  maxDuration: '最长时长(秒)',
  flightNumber: '航班号',
  updateType: '变更类型',
  changeType: '变更类型',
  updateContent: '变更内容',
  changeDescription: '变更说明',
  originalGate: '原登机口',
  newGate: '新登机口',
  originalTime: '原计划时间',
  newTime: '变更后时间',
  baggageInfo: '行李信息',
  meetingNotice: '会合提示',
  assistanceType: '协助类型',
  message: '消息内容',
  priority: '优先级',
  zone: '区域',
  x: 'X坐标',
  y: 'Y坐标',
  selectedPois: '关联点位'
}

// 步骤输入参数：常见枚举值中文映射
export const INPUT_PARAM_VALUE_LABELS = {
  BARRIER_FREE: '无障碍优先',
  SHORTEST: '最短路径',
  FASTEST: '最快路径',
  AUTO: '自动',
  MANUAL: '手动',
  WARNING: '告警',
  INFO: '提示',
  CRITICAL: '紧急',
  TEXT: '文本',
  IMAGE: '图片',
  VIDEO: '视频',
  BOTH: '语音+屏幕',
  VOICE: '语音',
  SCREEN: '屏幕',
  LEAD: '引导同行',
  FOLLOW: '跟随陪同',
  DELAY: '航班延误',
  EARLY: '航班提前',
  GATE_CHANGE: '登机口变更',
  CANCEL: '航班取消'
}

export function translateEventType(eventType) {
  if (!eventType) return '—'
  return EVENT_TYPE_LABELS[eventType] || eventType
}

export function translateEventReasonCode(reasonCode) {
  if (!reasonCode) return ''
  return EVENT_REASON_LABELS[reasonCode] || reasonCode
}

export function translateTaskFamilyName(family, taskDefinitions = []) {
  if (!family) return '未指定'
  const found = (taskDefinitions || []).find((d) => d.definitionCode === family)
  if (found?.taskName) return found.taskName
  return translateTaskFamily(family)
}

export function resolvePoiDisplayName(value, pois = DEFAULT_TERMINAL_POIS) {
  if (value == null || String(value).trim() === '') return '—'
  const text = String(value).trim()
  const list = Array.isArray(pois) && pois.length ? pois : DEFAULT_TERMINAL_POIS
  const exact = list.find((p) => p.poiCode === text || p.poiName === text)
  if (exact) return exact.poiName
  const resolved = resolveLocation(text, list)
  if (resolved?.label) return resolved.label
  return text
}

function formatParamSourceRef(source) {
  if (!source) return '—'
  const text = String(source)
  if (text.startsWith('TEMPLATE_INPUT.')) {
    const key = text.slice('TEMPLATE_INPUT.'.length)
    return `模板输入·${INPUT_PARAM_KEY_LABELS[key] || key}`
  }
  const stepMatch = text.match(/^STEP(\d+)_OUTPUT\.(.+)$/)
  if (stepMatch) {
    const key = stepMatch[2]
    return `步骤${stepMatch[1]}输出·${INPUT_PARAM_KEY_LABELS[key] || key}`
  }
  return text
}

function formatParamValue(key, value, pois) {
  if (value == null) return '—'
  if (key === 'baggageInfo') {
    let parsed = value
    if (typeof value === 'string') {
      try { parsed = JSON.parse(value) } catch { parsed = null }
    }
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
      if (parsed.length != null && parsed.width != null && parsed.height != null) {
        const parts = [`${parsed.length}×${parsed.width}×${parsed.height} cm`]
        if (parsed.totalDimensionCm != null) {
          parts.push(parsed.dimensionThresholdCm != null
            ? `总尺寸 ${parsed.totalDimensionCm} cm（阈值 ${parsed.dimensionThresholdCm} cm）`
            : `总尺寸 ${parsed.totalDimensionCm} cm`)
        }
        if (parsed.weight != null) {
          parts.push(parsed.weightThresholdKg != null
            ? `重 ${parsed.weight} kg（阈值 ${parsed.weightThresholdKg} kg）`
            : `重 ${parsed.weight} kg`)
        }
        if (typeof parsed.isOversize === 'boolean') {
          parts.push(`判定：${parsed.isOversize ? '超规' : '正常'}`)
        }
        return parts.join('，')
      }
      return Object.entries(parsed)
        .map(([k, v]) => `${INPUT_PARAM_KEY_LABELS[k] || k}：${formatParamValue(k, v, pois)}`)
        .join('；')
    }
  }
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (typeof value === 'number') return String(value)
  if (typeof value === 'string') {
    const trimmed = value.trim()
    if (INPUT_PARAM_VALUE_LABELS[trimmed]) return INPUT_PARAM_VALUE_LABELS[trimmed]
    if (['targetLocation', 'origin', 'destination', 'startLocation', 'targetCounter', 'baggageLocation', 'originalGate', 'newGate'].includes(key)) {
      return resolvePoiDisplayName(trimmed, pois)
    }
    const list = Array.isArray(pois) && pois.length ? pois : DEFAULT_TERMINAL_POIS
    const exactPoi = list.find((p) => p.poiCode === trimmed)
    if (exactPoi) return exactPoi.poiName
    return trimmed
  }
  if (Array.isArray(value)) {
    return value.map((item) => (typeof item === 'object' ? JSON.stringify(item) : String(item))).join('、')
  }
  if (typeof value === 'object') {
    return Object.entries(value)
      .map(([k, v]) => `${INPUT_PARAM_KEY_LABELS[k] || k}：${formatParamValue(k, v, pois)}`)
      .join('；')
  }
  return String(value)
}

/**
 * 将候选步骤的输入参数（inputParams 对象或 paramMapping 数组）格式化为易读的中文键值对数组；
 * 无法识别的自定义参数名或参数值保留原样。
 */
export function formatStepInputParamEntries(record, pois = DEFAULT_TERMINAL_POIS) {
  const raw = record?.inputParams ?? record?.paramMapping
  if (!raw) return []
  if (Array.isArray(raw)) {
    return raw.map((item) => ({
      label: INPUT_PARAM_KEY_LABELS[item?.target] || item?.target || '参数',
      value: formatParamSourceRef(item?.source)
    }))
  }
  if (typeof raw === 'object') {
    return Object.entries(raw).map(([key, value]) => ({
      label: INPUT_PARAM_KEY_LABELS[key] || key,
      value: formatParamValue(key, value, pois)
    }))
  }
  return [{ label: '参数', value: String(raw) }]
}
