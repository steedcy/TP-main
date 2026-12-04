// 统一时间显示格式：去掉后端 LocalDateTime 序列化自带的末尾 6 位微秒数字，输出 YYYY-MM-DD HH:mm:ss。
const pad = (n) => String(n).padStart(2, '0')

export function formatDateTime(value, fallback = '—') {
  if (value == null || value === '') return fallback
  if (value instanceof Date) {
    if (Number.isNaN(value.getTime())) return fallback
    return `${value.getFullYear()}-${pad(value.getMonth() + 1)}-${pad(value.getDate())} ${pad(value.getHours())}:${pad(value.getMinutes())}:${pad(value.getSeconds())}`
  }
  const str = String(value).trim()
  if (!str) return fallback
  const match = str.match(/^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}:\d{2})(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?$/)
  if (match) {
    return `${match[1]} ${match[2]}`
  }
  return str
}
