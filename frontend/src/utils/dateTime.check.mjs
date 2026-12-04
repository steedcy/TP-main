import assert from 'node:assert/strict'
import { formatDateTime } from './dateTime.js'

assert.equal(formatDateTime('2026-12-03T14:48:49.123456'), '2026-12-03 14:48:49')
assert.equal(formatDateTime('2026-12-03 14:48:49.000123'), '2026-12-03 14:48:49')
assert.equal(formatDateTime('2026-12-03T14:48:49'), '2026-12-03 14:48:49')
assert.equal(formatDateTime('2026-12-03T14:48:49.123456Z'), '2026-12-03 14:48:49')
assert.equal(formatDateTime(new Date(2026, 11, 3, 9, 5, 7)), '2026-12-03 09:05:07')
assert.equal(formatDateTime(null), '—')
assert.equal(formatDateTime(''), '—')
assert.equal(formatDateTime(undefined, '未冻结'), '未冻结')
console.log('dateTime checks passed')
