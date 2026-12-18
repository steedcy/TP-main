// 任务列表的筛选默认值与行样式（SRS_F020.R04、R06，DEF-S3-006、060）。纯函数，不依赖 Vue，便于自检。

// 默认时间范围：当天 00:00:00 到 23:59:59。传入“现在”便于测试；返回 [start, end] 的 Date。
export function todayRange(now = new Date()) {
  const start = new Date(now.getFullYear(), now.getMonth(), now.getDate(), 0, 0, 0)
  const end = new Date(now.getFullYear(), now.getMonth(), now.getDate(), 23, 59, 59)
  return [start, end]
}

// 默认近 N 日时间范围（含当天共 N 个自然日）：从 N-1 天前 00:00:00 到今天 23:59:59。
export function recentDaysRange(days = 7, now = new Date()) {
  const start = new Date(now.getFullYear(), now.getMonth(), now.getDate() - Math.max(0, days - 1), 0, 0, 0)
  const end = new Date(now.getFullYear(), now.getMonth(), now.getDate(), 23, 59, 59)
  return [start, end]
}

// 从总览带状态、编号或任务族跳转进来时，不再叠加默认时间范围，否则会把历史任务过滤掉，看不到总览统计的那批。
export function shouldDefaultToToday(query = {}) {
  return !(query.status || query.taskCode || query.taskFamily || query.goalKeyword)
}

const pad = (n) => String(n).padStart(2, '0')
export function formatLocal(date) {
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

export function formatDateOnly(date) {
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

function isDigit(ch) {
  const code = ch.charCodeAt(0)
  return code >= 48 && code <= 57
}

function isIsoDateOnly(val) {
  if (val.length !== 10 || val[4] !== '-' || val[7] !== '-') return false
  for (let i = 0; i < 10; i++) {
    if (i === 4 || i === 7) continue
    if (!isDigit(val[i])) return false
  }
  return true
}

function normalizeRangeBound(val, isEnd) {
  if (typeof val !== 'string') return formatLocal(val)
  return isIsoDateOnly(val) ? `${val}T${isEnd ? '23:59:59' : '00:00:00'}` : val
}

// 请求参数：空白关键字不传，时间范围有效才传，支持分页参数（DEF-S3-115）。
export function buildListParams({ status, taskCode, taskFamily, goalKeyword, range, page, size }) {
  const params = {
    status: status || undefined,
    taskCode: taskCode?.trim() || undefined,
    taskFamily: taskFamily || undefined,
    goalKeyword: goalKeyword?.trim() || undefined
  }
  if (page) params.page = page
  if (size) params.size = size
  if (Array.isArray(range) && range.length === 2 && range[0] && range[1]) {
    // 范围可以是 Date、YYYY-MM-DD 日期字符串，或完整的 ISO 字符串
    params.createdFrom = normalizeRangeBound(range[0], false)
    params.createdTo = normalizeRangeBound(range[1], true)
  }
  return params
}

// 状态强调：待人工用醒目的橙色，失败用红色，其余不加强调。同时给标签和整行，颜色之外还有文字，不只靠颜色区分。
export function statusTagColor(status) {
  return { PENDING_MANUAL: 'orange', FAILED: 'red', MANUAL_TERMINATED: 'default', EXECUTING: 'blue', DOWNGRADING: 'gold', COMPLETED: 'green' }[status]
}

export function rowClassName(record) {
  return record?.status === 'PENDING_MANUAL' ? 'row-pending-manual' : ''
}
