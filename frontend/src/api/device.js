import request from './request'

// 对应附录B 6.3节设备档案与设备代理模块
export function listDevices(params) {
  return request.get('/devices', { params })
}

export function getDevice(deviceCode) {
  return request.get(`/devices/${deviceCode}`)
}

export function createDevice(data) {
  return request.post('/devices', data)
}

export function updateDevice(deviceCode, data) {
  return request.put(`/devices/${deviceCode}`, data)
}

export function testConnection(deviceCode) {
  return request.post(`/devices/${deviceCode}/connection-test`)
}

export function retryDeviceOnboarding(deviceCode) {
  return request.post(`/devices/${deviceCode}/onboarding/retry`)
}

export function rotateDeviceToken(deviceCode) {
  return request.post(`/devices/${deviceCode}/device-token/rotate`)
}

export function syncSimulatorTokens(data = { reissueTokens: true, skipAlive: false }) {
  return request.post('/devices/simulators/sync-tokens', data)
}

export function updateDeviceStatus(deviceCode, status) {
  return request.post(`/devices/${deviceCode}/status`, { status })
}

export function deleteDevice(deviceCode) {
  return request.delete(`/devices/${deviceCode}`)
}

export function listAgents(params) {
  return request.get('/device-agents', { params })
}

export function createAgent(deviceCode) {
  return request.post('/device-agents', { deviceCode })
}

export function getAgent(agentId) {
  return request.get(`/device-agents/${agentId}`)
}

export function disableAgent(agentId) {
  return request.post(`/device-agents/${agentId}/disable`, { confirmed: true })
}

export function getAgentTimeline(agentId) {
  return request.get(`/device-agents/${agentId}/timeline`)
}

export function getHeartbeatTimeout() {
  return request.get('/settings/heartbeat-timeout')
}

export function updateHeartbeatTimeout(seconds) {
  return request.put('/settings/heartbeat-timeout', { seconds })
}

export function listPresetAreas() {
  return request.get('/devices/preset-areas')
}
