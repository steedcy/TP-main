// 系统预置8类标准能力类型，不可新增或删除（对应5.2.4A业务规则2、V1.4正文8.4.2节）
export const CAPABILITY_TYPES = [
  { value: 'CAP_INFO_DISPLAY', label: '综合信息展示' },
  { value: 'CAP_BAGGAGE_MEASURE', label: '行李尺寸重量测量' },
  { value: 'CAP_OVERSIZE_ALERT', label: '超规事件上报' },
  { value: 'CAP_FLIGHT_UPDATE', label: '航班变更信息发布' },
  { value: 'CAP_NAVIGATION', label: '空间引导' },
  { value: 'CAP_ESCORT', label: '陪同服务' },
  { value: 'CAP_NOTIFICATION', label: '现场通知' },
  { value: 'CAP_SIM_STATUS', label: '仿真状态生成' }
]

export function capabilityLabel(code) {
  return CAPABILITY_TYPES.find(c => c.value === code)?.label || code
}

const CAPABILITY_LABEL_MAP = Object.freeze(
  Object.fromEntries(CAPABILITY_TYPES.map(c => [c.value, c.label]))
)

function isWordChar(ch) {
  const code = ch.charCodeAt(0)
  return (code >= 48 && code <= 57) || (code >= 65 && code <= 90) || (code >= 97 && code <= 122) || code === 95
}

export function replaceCapabilityCodesInText(text) {
  if (!text) return text
  const str = String(text)
  let out = ''
  let i = 0
  while (i < str.length) {
    if (isWordChar(str[i])) {
      let j = i + 1
      while (j < str.length && isWordChar(str[j])) j++
      const token = str.slice(i, j)
      out += CAPABILITY_LABEL_MAP[token] || token
      i = j
    } else {
      out += str[i]
      i++
    }
  }
  return out
}

// 系统预置5类设备类型，不可新增或删除（对应5.2.1、5.2.4A业务规则1）
export const DEVICE_TYPES = [
  { value: 'SMART_DISPLAY', label: '智慧航显' },
  { value: 'BAGGAGE_SCANNER', label: '智能行李测量设备' },
  { value: 'FLIGHT_DELAY_BOARD', label: '航延屏' },
  { value: 'MOBILE_ROBOT', label: '移动服务机器人' },
  { value: 'SIMULATOR', label: '仿真体' }
]

export function deviceTypeLabel(code) {
  return DEVICE_TYPES.find(t => t.value === code)?.label || code
}

export const PARAM_TYPES = ['String', 'Integer', 'Boolean', 'Double']

// 基线模板意图枚举，对应5.3.1界面元素"模板意图"、附录B 6.6节templateIntent
export const TEMPLATE_INTENTS = [
  { value: 'OVERSIZE_BAGGAGE_HANDLING', label: '超规行李处置' },
  { value: 'SPECIAL_PASSENGER_SERVICE', label: '特殊旅客服务' },
  { value: 'FLIGHT_CHANGE_RESPONSE', label: '航班变更应对' },
  { value: 'EXTENDED', label: '已扩展任务定义' }
]

export function templateIntentLabel(code) {
  return TEMPLATE_INTENTS.find(t => t.value === code)?.label || code
}

// 8 类标准能力协议固定参数兜底定义（对应 JSAICCSKCX-141，与后端能力模板协议保持一致）
export const STANDARD_CAPABILITY_PARAMS = Object.freeze({
  CAP_INFO_DISPLAY: {
    inputParams: [
      { name: 'contentType', type: 'String', required: true, defaultValue: 'TEXT', range: 'TEXT/IMAGE/VIDEO/HTML' },
      { name: 'contentData', type: 'String', required: true, defaultValue: '引导信息提示', range: '展示内容文本' },
      { name: 'displayDuration', type: 'Integer', required: true, defaultValue: '60', range: '5~300' }
    ],
    outputParams: [
      { name: 'displayStatus', type: 'String', required: true },
      { name: 'actualDuration', type: 'Integer', required: true },
      { name: 'errorMessage', type: 'String', required: false }
    ]
  },
  CAP_BAGGAGE_MEASURE: {
    inputParams: [
      { name: 'measureMode', type: 'String', required: true, defaultValue: 'AUTO', range: 'AUTO/MANUAL' },
      { name: 'timeout', type: 'Integer', required: true, defaultValue: '30', range: '10~60' }
    ],
    outputParams: [
      { name: 'length', type: 'Double', required: true },
      { name: 'width', type: 'Double', required: true },
      { name: 'height', type: 'Double', required: true },
      { name: 'weight', type: 'Double', required: true },
      { name: 'isOversize', type: 'Boolean', required: true },
      { name: 'measureStatus', type: 'String', required: true },
      { name: 'baggageInfo', type: 'String', required: true }
    ]
  },
  CAP_OVERSIZE_ALERT: {
    inputParams: [
      { name: 'baggageInfo', type: 'String', required: true, defaultValue: '{"length":80,"width":55,"height":35,"weight":35}', range: '超规行李JSON信息' },
      { name: 'alertLevel', type: 'String', required: true, defaultValue: 'WARNING', range: 'WARNING/ERROR' }
    ],
    outputParams: [
      { name: 'alertId', type: 'String', required: true },
      { name: 'reportStatus', type: 'String', required: true },
      { name: 'reportTime', type: 'String', required: true }
    ]
  },
  CAP_FLIGHT_UPDATE: {
    inputParams: [
      { name: 'flightNumber', type: 'String', required: true, defaultValue: 'CA1234', range: '航班号' },
      { name: 'updateType', type: 'String', required: true, defaultValue: 'GATE_CHANGE', range: 'DELAY/EARLY/GATE_CHANGE/CANCEL' },
      { name: 'updateContent', type: 'String', required: true, defaultValue: '航班登机口变更通知', range: '变更说明' },
      { name: 'displayDuration', type: 'Integer', required: true, defaultValue: '60', range: '10~600' }
    ],
    outputParams: [
      { name: 'publishStatus', type: 'String', required: true },
      { name: 'publishTime', type: 'String', required: true }
    ]
  },
  CAP_NAVIGATION: {
    inputParams: [
      { name: 'targetLocation', type: 'String', required: true, defaultValue: 'GATE_04', range: '目标点位编码' },
      { name: 'routePreference', type: 'String', required: true, defaultValue: 'BARRIER_FREE', range: 'SHORTEST/BARRIER_FREE' }
    ],
    outputParams: [
      { name: 'routeGenerated', type: 'Boolean', required: true },
      { name: 'estimatedDistance', type: 'Double', required: true },
      { name: 'estimatedDuration', type: 'Integer', required: true },
      { name: 'waypointCount', type: 'Integer', required: true }
    ]
  },
  CAP_ESCORT: {
    inputParams: [
      { name: 'targetLocation', type: 'String', required: true, defaultValue: 'GATE_04', range: '目标点位编码' },
      { name: 'escortMode', type: 'String', required: true, defaultValue: 'LEAD', range: 'LEAD/FOLLOW' },
      { name: 'maxDuration', type: 'Integer', required: true, defaultValue: '600', range: '60~1800' }
    ],
    outputParams: [
      { name: 'arrivalStatus', type: 'String', required: true },
      { name: 'actualDistance', type: 'Double', required: true },
      { name: 'actualDuration', type: 'Integer', required: true }
    ]
  },
  CAP_NOTIFICATION: {
    inputParams: [
      { name: 'notificationType', type: 'String', required: true, defaultValue: 'BOTH', range: 'VOICE/TEXT/BOTH' },
      { name: 'notificationContent', type: 'String', required: true, defaultValue: '请现场服务人员协助引导旅客', range: '通知内容' },
      { name: 'repeatCount', type: 'Integer', required: true, defaultValue: '1', range: '1~5' }
    ],
    outputParams: [
      { name: 'notificationStatus', type: 'String', required: true },
      { name: 'actualRepeatCount', type: 'Integer', required: true }
    ]
  },
  CAP_SIM_STATUS: {
    inputParams: [
      { name: 'scenarioResult', type: 'String', required: true, defaultValue: 'SUCCESS', range: 'SUCCESS/FAILED/TIMEOUT/NO_FEEDBACK/NO_OBJECT/LOST_TARGET' }
    ],
    outputParams: [
      { name: 'status', type: 'String', required: true },
      { name: 'reportedAt', type: 'String', required: true }
    ]
  }
})
