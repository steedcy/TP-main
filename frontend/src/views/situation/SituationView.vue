<template>
  <section class="situation-page">
    <header class="page-header">
      <div>
        <h1>二维态势</h1>
        <p>候机楼矢量平面图（2000 × 600）· 坐标原点位于左上角，单位为像素</p>
      </div>
      <a-space wrap>
        <a-tag color="blue">自动刷新 {{ refreshInterval }} 秒</a-tag>
        <span class="updated-at">最近更新：{{ generatedAtLabel }}</span>
        <a-button :loading="loading" @click="loadSnapshot">刷新</a-button>
      </a-space>
    </header>

    <a-alert v-if="snapshotError" type="warning" show-icon style="margin-bottom: 12px" :message="snapshotError" description="保留上次成功获取的数据；连接恢复后自动更新。" />
    <a-alert v-if="unpositionedDevices.length" type="info" show-icon style="margin-bottom: 12px"
             :message="`${unpositionedDevices.length} 个设备缺少有效坐标或超出底图范围，仅在下方列表展示`" />
    <a-card class="map-card" :body-style="{ padding: '12px' }">
      <div class="map-toolbar">
        <a-space wrap>
          <a-button aria-label="放大底图" @click="zoomBy(1.25)">＋</a-button>
          <a-button aria-label="缩小底图" @click="zoomBy(0.8)">－</a-button>
          <a-button @click="fitWidth">适应宽度</a-button>
          <a-button @click="fitAll">查看全图</a-button>
          <span class="zoom-label">{{ Math.round(zoom * 100) }}%</span>
        </a-space>
        <div class="filter-group">
          <a-checkbox-group v-model:value="selectedTypes" class="type-filter">
            <a-checkbox v-for="type in BUSINESS_DEVICE_TYPES" :key="type.value" :value="type.value">{{ type.label }}</a-checkbox>
          </a-checkbox-group>
          <a-radio-group v-model:value="deviceFormFilter" size="small" button-style="solid" class="form-filter">
            <a-radio-button v-for="opt in DEVICE_FORM_OPTIONS" :key="opt.value" :value="opt.value">{{ opt.label }}</a-radio-button>
          </a-radio-group>
        </div>
        <span class="cursor-coordinate" aria-live="polite">
          鼠标坐标：<template v-if="cursorCoordinate">X {{ coordinate(cursorCoordinate.x) }}, Y {{ coordinate(cursorCoordinate.y) }}</template><template v-else>—</template>
        </span>
        <a-space wrap class="map-legend">
          <span><i class="legend-dot online"></i>在线空闲</span>
          <span><i class="legend-dot busy"></i>在线忙碌</span>
          <span><i class="legend-dot offline"></i>离线/停用</span>
        </a-space>
      </div>

      <div
        ref="viewportRef"
        class="map-viewport"
        :class="{ dragging }"
        @wheel.prevent="handleWheel"
        @pointerdown="startPan"
        @pointermove="movePan"
        @pointerup="endPan"
        @pointercancel="endPan"
        @pointerleave="handlePointerLeave"
      >
        <div
          class="map-canvas"
          :style="canvasStyle"
        >
          <svg class="floorplan" viewBox="0 0 2000 600" preserveAspectRatio="none" aria-label="候机楼矢量平面图">
            <rect x="40" y="40" width="1920" height="480" fill="#f5f6f8" stroke="#bfbfbf" stroke-width="2" />
            <!-- 候机区（安检隔离区内，与背景区分颜色） -->
            <rect x="40" y="40" width="1920" height="195" fill="#dbeafe" fill-opacity="0.85" stroke="#3b82f6" stroke-width="1.5" stroke-dasharray="8 6" />
            <!-- 中间分隔带：左侧/右侧不可通行商铺区 + 中央可通行安全检查 -->
            <rect x="40" y="235" width="840" height="106" fill="#6b7280" fill-opacity="0.65" stroke="#434343" stroke-width="1.5" />
            <rect x="880" y="235" width="316" height="106" fill="#b5f5ec" fill-opacity="0.8" stroke="#08979c" stroke-width="2" />
            <text x="1038" y="294" text-anchor="middle" fill="#006d75" font-size="18" font-weight="600">安全检查</text>
            <rect x="1196" y="235" width="764" height="106" fill="#6b7280" fill-opacity="0.65" stroke="#434343" stroke-width="1.5" />
            <!-- 值机区（安检隔离区外） -->
            <rect x="40" y="341" width="1920" height="179" fill="#ecfdf5" fill-opacity="0.75" stroke="#10b981" stroke-width="1.5" stroke-dasharray="8 6" />
            <!-- 6个登机口与3个出入口示意 -->
            <g fill="#1677ff" font-size="14" font-weight="600" text-anchor="middle">
              <text x="239" y="58">1号登机口</text><text x="482" y="58">2号登机口</text>
              <text x="719" y="58">3号登机口</text><text x="1022" y="58">4号登机口</text>
              <text x="1257" y="58">5号登机口</text><text x="1685" y="58">6号登机口</text>
            </g>
            <g fill="#595959" font-size="14" font-weight="600" text-anchor="middle">
              <text x="311" y="514">1号门</text>
              <text x="1036" y="514">2号门</text>
              <text x="1877" y="514">3号门</text>
            </g>
          </svg>
          <button
            v-for="device in positionedDevices"
            :key="device.deviceCode"
            class="device-marker"
            :class="markerClass(device)"
            :style="{ ...markerStyle(device), zIndex: markerZIndex(device, selectedDevice?.deviceCode) }"
            :title="markerTitle(device)"
            @pointerdown.stop
            @click.stop="handleMarkerClick(device)"
          >
            <span class="marker-dot"></span>
            <span class="marker-label">{{ device.deviceName || device.deviceCode }}</span>
          </button>
        </div>
        <div v-if="!mapLoaded && !mapError" class="map-message">正在加载 F2 底图…</div>
        <a-alert v-if="mapError" class="map-error" type="error" show-icon message="F2.jpg 底图加载失败" description="请确认前端静态资源目录中存在 F2.jpg。" />
        <div v-if="!devices.length && !loading && !snapshotError" class="empty-overlay">当前没有已登记的设备代理</div>
      </div>
      <div class="map-hint">按住鼠标左键拖动平移；滚动鼠标滚轮缩放；也可使用上方按钮。设备坐标按图片左上角原点同比例定位；更换底图尺寸或裁剪范围须重新标定坐标。</div>
    </a-card>

    <a-card title="仿真体及设备代理状态" class="device-card">
      <a-table :data-source="filteredDevices" :columns="columns" row-key="deviceCode" :pagination="{ pageSize: 10, showSizeChanger: false }" size="small" :scroll="{ x: 900 }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'type'">
            {{ deviceTypeLabel(record.simulatedDeviceType || record.deviceTypeCode) }}
            <a-tag v-if="record.simulatedDeviceType" color="cyan">仿真体</a-tag>
          </template>
          <template v-else-if="column.key === 'status'">
            <a-tag :color="statusColor(record)">{{ statusLabel(record) }}</a-tag>
          </template>
          <template v-else-if="column.key === 'position'">
            {{ markerPosition(record) ? `${coordinate(record.location?.x)}, ${coordinate(record.location?.y)}` : '无有效坐标' }}
          </template>
          <template v-else-if="column.key === 'lastReportedAt'">
            <span :class="reportedAtClass(record)">{{ record.lastReportedAt || '—' }}</span>
            <a-tag v-if="offlineSummary(record)" color="red" style="margin-left: 6px">{{ offlineSummary(record).reason }}</a-tag>
          </template>
        </template>
      </a-table>
    </a-card>

    <a-modal v-model:open="detailOpen" :title="selectedDevice?.deviceName || '设备详情'" :footer="null">
      <a-descriptions v-if="selectedDevice" :column="1" bordered size="small">
        <a-descriptions-item label="设备编码">{{ selectedDevice.deviceCode }}</a-descriptions-item>
        <!-- 同坐标重叠设备快捷切换（DEF-S3-048） -->
        <a-descriptions-item v-if="overlappingPeers.length" label="同坐标重叠设备" :span="2">
          <div style="display: flex; flex-direction: column; gap: 6px;">
            <span style="color: #666">当前位置存在 {{ overlappingPeers.length + 1 }} 个设备，支持直接切换：</span>
            <a-space wrap>
              <a-button
                v-for="peer in overlappingPeers"
                :key="peer.deviceCode"
                size="small"
                type="dashed"
                @click="selectedDevice = peer"
              >
                切换至 {{ peer.deviceName || peer.deviceCode }}（{{ statusLabel(peer) }}）
              </a-button>
            </a-space>
          </div>
        </a-descriptions-item>
        <a-descriptions-item label="代理编码">{{ selectedDevice.agentId }}</a-descriptions-item>
        <a-descriptions-item label="设备类型">{{ deviceTypeLabel(selectedDevice.simulatedDeviceType || selectedDevice.deviceTypeCode) }}</a-descriptions-item>
        <a-descriptions-item label="在线/工作状态">{{ statusLabel(selectedDevice) }}</a-descriptions-item>
        <a-descriptions-item label="所属区域">{{ selectedDevice.location?.zone || '—' }}</a-descriptions-item>
        <a-descriptions-item label="坐标（左上角原点）">{{ markerPosition(selectedDevice) ? `X ${coordinate(selectedDevice.location?.x)}, Y ${coordinate(selectedDevice.location?.y)}` : '无有效坐标' }}</a-descriptions-item>
        <a-descriptions-item label="已启用能力摘要">{{ (selectedDevice.capabilityTypes || []).map(capabilityLabel).join('、') || '无已启用能力' }}</a-descriptions-item>
        <a-descriptions-item label="当前任务">
          <router-link v-if="canViewTasks && selectedDevice.currentTaskId" :to="`/tasks/${selectedDevice.currentTaskId}`">任务 {{ selectedDevice.currentTaskId }}</router-link>
          <span v-else>{{ selectedDevice.currentTaskId ?? '—' }}</span>
        </a-descriptions-item>
        <a-descriptions-item label="最后上报"><span :class="reportedAtClass(selectedDevice)">{{ selectedDevice.lastReportedAt || '—' }}</span></a-descriptions-item>
        <!-- 离线代理：原因码、离线时间和对任务的影响（DEF-S3-047） -->
        <template v-if="offlineSummary(selectedDevice)">
          <a-descriptions-item label="离线原因码"><a-tag color="red">{{ offlineSummary(selectedDevice).reason }}</a-tag></a-descriptions-item>
          <a-descriptions-item label="离线时间">{{ offlineSummary(selectedDevice).offlineAt || '—' }}</a-descriptions-item>
          <a-descriptions-item label="对任务的影响" :span="2">{{ offlineSummary(selectedDevice).impact }}</a-descriptions-item>
        </template>
      </a-descriptions>
    </a-modal>

    <!-- 同状态同坐标重叠候选选择器（DEF-S3-048，DEF-S3-118 动态快照同步） -->
    <a-modal
      v-model:open="candidateModalVisible"
      title="选择重叠设备"
      :footer="null"
      :width="540"
    >
      <div style="margin-bottom: 12px; color: #555;">
        当前坐标（X {{ coordinate(candidateCoordinate.x) }}, Y {{ coordinate(candidateCoordinate.y) }}）存在 {{ candidateDevices.length }} 个重叠设备，请选择目标设备查看详情：
      </div>
      <a-list item-layout="horizontal" :data-source="candidateDevices" size="small" bordered>
        <template #renderItem="{ item }">
          <a-list-item>
            <template #actions>
              <a-button type="primary" size="small" @click="selectCandidate(item)">查看详情</a-button>
            </template>
            <a-list-item-meta>
              <template #title>
                <a-button type="link" style="padding: 0; font-weight: 600" @click="selectCandidate(item)">
                  {{ item.deviceName || item.deviceCode }}
                </a-button>
                <a-tag :color="statusColor(item)" style="margin-left: 8px">{{ statusLabel(item) }}</a-tag>
              </template>
              <template #description>
                <div>设备编码：{{ item.deviceCode }} · 设备类型：{{ deviceTypeLabel(item.simulatedDeviceType || item.deviceTypeCode) }}</div>
                <div v-if="item.capabilityTypes && item.capabilityTypes.length">
                  已启用能力：{{ item.capabilityTypes.map(capabilityLabel).join('、') }}
                </div>
                <div v-if="offlineSummary(item)" style="color: #cf1322">
                  离线原因：{{ offlineSummary(item).reason }} · {{ offlineSummary(item).impact }}
                </div>
              </template>
            </a-list-item-meta>
          </a-list-item>
        </template>
      </a-list>
    </a-modal>
  </section>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import request from '../../api/request'
import { markerZIndex, offlineSummary, reportedAtClass, findOverlappingDevices, hasSameTierOverlap } from '../../utils/situationMarkers'
import { DEVICE_TYPES, deviceTypeLabel, capabilityLabel } from '../../constants/capability'
import { useAuthStore } from '../../store/auth'
import { formatDateTime } from '../../utils/dateTime'

const MAP_WIDTH = 2000
const MAP_HEIGHT = 600
const DEFAULT_CENTER_X = 1000
const DEFAULT_CENTER_Y = 280
const viewportRef = ref(null)
const viewportSize = ref({ width: 0, height: 0 })
const devices = ref([])
const BUSINESS_DEVICE_TYPES = DEVICE_TYPES.filter(type => type.value !== 'SIMULATOR')
const DEVICE_FORM_OPTIONS = [
  { value: 'ALL', label: '全部设备' },
  { value: 'REAL', label: '仅真实设备' },
  { value: 'SIMULATOR', label: '仅仿真体' }
]
const selectedTypes = ref(BUSINESS_DEVICE_TYPES.map(type => type.value))
const deviceFormFilter = ref('ALL')
const canViewTasks = computed(() => ['OPERATOR', 'SYSTEM_ADMIN'].includes(useAuthStore().role))
const filteredDevices = computed(() => devices.value.filter((device) => {
  const effectiveType = device.simulatedDeviceType || device.deviceTypeCode
  if (!selectedTypes.value.includes(effectiveType)) return false
  const isSimulator = Boolean(device.simulatedDeviceType) || device.deviceTypeCode === 'SIMULATOR'
  if (deviceFormFilter.value === 'REAL') return !isSimulator
  if (deviceFormFilter.value === 'SIMULATOR') return isSimulator
  return true
}))
const positionedDevices = computed(() => filteredDevices.value.filter(device => markerPosition(device)))
const unpositionedDevices = computed(() => filteredDevices.value.filter(device => !markerPosition(device)))
const loading = ref(false)
const snapshotError = ref('')
const generatedAt = ref('')
const refreshInterval = ref(5)
const zoom = ref(1)
const pan = ref({ x: 0, y: 0 })
const dragging = ref(false)
const mapLoaded = ref(true)
const mapError = ref(false)
const cursorCoordinate = ref(null)
const selectedDevice = ref(null)
const candidateAnchorLocation = ref(null)
const candidateModalVisible = ref(false)

const candidateDevices = computed(() => {
  if (!candidateAnchorLocation.value) return []
  const virtualAnchor = { location: candidateAnchorLocation.value }
  return findOverlappingDevices(virtualAnchor, positionedDevices.value)
})

const candidateCoordinate = computed(() => {
  if (candidateAnchorLocation.value && candidateAnchorLocation.value.x != null) {
    return candidateAnchorLocation.value
  }
  return candidateDevices.value[0]?.location || { x: null, y: null }
})

const overlappingPeers = computed(() => {
  if (!selectedDevice.value) return []
  return findOverlappingDevices(selectedDevice.value, positionedDevices.value)
    .filter(d => d.deviceCode !== selectedDevice.value.deviceCode)
})

function handleMarkerClick(device) {
  if (hasSameTierOverlap(device, positionedDevices.value)) {
    candidateAnchorLocation.value = {
      x: Number(device.location?.x),
      y: Number(device.location?.y)
    }
    candidateModalVisible.value = true
  } else {
    selectedDevice.value = device
  }
}

function selectCandidate(device) {
  selectedDevice.value = devices.value.find(d => d.deviceCode === device.deviceCode) || device
  candidateModalVisible.value = false
}
const detailOpen = computed({
  get: () => Boolean(selectedDevice.value),
  set: (value) => { if (!value) selectedDevice.value = null }
})
let timer
let resizeObserver
let dragOrigin

const columns = [
  { title: '设备编码', dataIndex: 'deviceCode', width: 130 },
  { title: '设备名称', dataIndex: 'deviceName', width: 160 },
  { title: '设备类型', key: 'type', width: 190 },
  { title: '区域', key: 'area', customRender: ({ record }) => record.location?.zone || '—', width: 150 },
  { title: '在线/工作状态', key: 'status', width: 150 },
  { title: '坐标 X, Y', key: 'position', width: 150 },
  { title: '当前任务', dataIndex: 'currentTaskId', width: 110 },
  { title: '最后上报时间', key: 'lastReportedAt', width: 190 }
]

const baseWidth = computed(() => viewportSize.value.width || 900)
const baseHeight = computed(() => baseWidth.value * MAP_HEIGHT / MAP_WIDTH)
const canvasStyle = computed(() => ({
  width: `${baseWidth.value}px`,
  height: `${baseHeight.value}px`,
  transform: `translate(${pan.value.x}px, ${pan.value.y}px) scale(${zoom.value})`
}))
const generatedAtLabel = computed(() => generatedAt.value ? formatDateTime(generatedAt.value) : '尚无数据')

function coordinate(value) {
  return value === null || value === undefined || value === '' ? '—' : Number(value).toFixed(1).replace(/\.0$/, '')
}

function markerPosition(device) {
  const rawX = device.location?.x
  const rawY = device.location?.y
  if (rawX === null || rawX === undefined || rawX === '' || rawY === null || rawY === undefined || rawY === '') return null
  const x = Number(rawX)
  const y = Number(rawY)
  if (!Number.isFinite(x) || !Number.isFinite(y) || x < 0 || x > MAP_WIDTH || y < 0 || y > MAP_HEIGHT) return null
  return { left: x / MAP_WIDTH * 100, top: y / MAP_HEIGHT * 100 }
}

function markerStyle(device) {
  const point = markerPosition(device)
  return { left: `${point.left}%`, top: `${point.top}%` }
}

function markerClass(device) {
  if (device.agentStatus !== 'ENABLED' || device.onlineStatus !== 'ONLINE') return 'marker-offline'
  return device.workStatus === 'BUSY' ? 'marker-busy' : 'marker-online'
}

function statusLabel(device) {
  if (device.agentStatus !== 'ENABLED') return '代理停用'
  if (device.onlineStatus !== 'ONLINE') return '离线'
  return device.workStatus === 'BUSY' ? '在线·忙碌' : '在线·空闲'
}

function statusColor(device) {
  if (device.agentStatus !== 'ENABLED' || device.onlineStatus !== 'ONLINE') return 'default'
  return device.workStatus === 'BUSY' ? 'orange' : 'green'
}

function markerTitle(device) {
  const baseTitle = `${device.deviceName || device.deviceCode} · ${statusLabel(device)} · X ${coordinate(device.location?.x)}, Y ${coordinate(device.location?.y)}`
  const overlaps = findOverlappingDevices(device, positionedDevices.value)
  if (overlaps.length > 1) {
    return `${baseTitle}（当前坐标存在 ${overlaps.length} 个重叠设备，点击选择目标）`
  }
  return baseTitle
}

async function loadSnapshot() {
  if (unmounted || loading.value) return
  loading.value = true
  try {
    const response = await request.get('/situation/snapshot', { silent: true, timeout: 10000 })
    if (unmounted) return
    devices.value = response.data?.agents || []
    if (selectedDevice.value) {
      selectedDevice.value = devices.value.find(device => device.deviceCode === selectedDevice.value.deviceCode) || null
    }
    generatedAt.value = response.data?.generatedAt || ''
    refreshInterval.value = Number(response.data?.refreshIntervalSeconds) || 5
    snapshotError.value = ''
  } catch (error) {
    if (unmounted) return
    const status = error.response?.status
    if (status === 401 || status === 403) stopSnapshotPoll()
    snapshotError.value = status === 401 ? '登录已过期，请重新登录'
      : status === 403 ? '无权限访问，该操作需要更高权限角色'
        : `态势刷新失败（${new Date().toLocaleString()}），正在自动重试`
  } finally {
    if (!unmounted) loading.value = false
  }
}

function updateViewport() {
  const el = viewportRef.value
  if (el) viewportSize.value = { width: el.clientWidth, height: el.clientHeight }
}

function fitWidth() {
  zoom.value = 1
  pan.value = { x: 0, y: 0 }
}

function centerAt(mapX, mapY, targetZoom = 1) {
  updateViewport()
  if (!viewportSize.value.width || !viewportSize.value.height) return false
  zoom.value = targetZoom
  const canvasX = (mapX / MAP_WIDTH) * baseWidth.value * targetZoom
  const canvasY = (mapY / MAP_HEIGHT) * baseHeight.value * targetZoom
  pan.value = {
    x: viewportSize.value.width / 2 - canvasX,
    y: viewportSize.value.height / 2 - canvasY
  }
  return true
}

function fitAll() {
  updateViewport()
  const ratio = Math.min(viewportSize.value.width / baseWidth.value, viewportSize.value.height / baseHeight.value)
  zoom.value = Math.max(0.05, Math.min(1, ratio))
  pan.value = { x: Math.max(0, (viewportSize.value.width - baseWidth.value * zoom.value) / 2), y: Math.max(0, (viewportSize.value.height - baseHeight.value * zoom.value) / 2) }
}

function zoomAt(nextZoom, clientX, clientY) {
  const el = viewportRef.value
  const rect = el?.getBoundingClientRect()
  const target = Math.max(0.08, Math.min(8, nextZoom))
  if (!rect) { zoom.value = target; return }
  const px = clientX - rect.left
  const py = clientY - rect.top
  const imageX = (px - pan.value.x) / zoom.value
  const imageY = (py - pan.value.y) / zoom.value
  zoom.value = target
  pan.value = { x: px - imageX * target, y: py - imageY * target }
}

function zoomBy(factor) {
  const rect = viewportRef.value?.getBoundingClientRect()
  if (rect) zoomAt(zoom.value * factor, rect.left + rect.width / 2, rect.top + rect.height / 2)
}

function handleWheel(event) {
  zoomAt(zoom.value * (event.deltaY < 0 ? 1.12 : 1 / 1.12), event.clientX, event.clientY)
}

function startPan(event) {
  if (event.button !== 0) return
  dragging.value = true
  dragOrigin = { x: event.clientX, y: event.clientY, panX: pan.value.x, panY: pan.value.y }
  event.currentTarget.setPointerCapture?.(event.pointerId)
}

function movePan(event) {
  if (dragging.value && dragOrigin) {
    pan.value = { x: dragOrigin.panX + event.clientX - dragOrigin.x, y: dragOrigin.panY + event.clientY - dragOrigin.y }
  }
  updateCursorCoordinate(event)
}

function updateCursorCoordinate(event) {
  const rect = viewportRef.value?.getBoundingClientRect()
  if (!rect || zoom.value <= 0) {
    cursorCoordinate.value = null
    return
  }
  const mapX = (event.clientX - rect.left - pan.value.x) / zoom.value * MAP_WIDTH / baseWidth.value
  const mapY = (event.clientY - rect.top - pan.value.y) / zoom.value * MAP_HEIGHT / baseHeight.value
  cursorCoordinate.value = mapX >= 0 && mapX <= MAP_WIDTH && mapY >= 0 && mapY <= MAP_HEIGHT
    ? { x: mapX, y: mapY }
    : null
}

function endPan() {
  dragging.value = false
  dragOrigin = null
}

function clearCursorCoordinate() {
  cursorCoordinate.value = null
}

function handlePointerLeave() {
  endPan()
  clearCursorCoordinate()
}

let initialCentered = false

let unmounted = false
function stopSnapshotPoll() {
  if (timer) {
    window.clearInterval(timer)
    timer = null
  }
}

onMounted(() => {
  unmounted = false
  stopSnapshotPoll()
  initialCentered = centerAt(DEFAULT_CENTER_X, DEFAULT_CENTER_Y, 1)
  resizeObserver = new ResizeObserver(() => {
    updateViewport()
    if (!initialCentered) {
      initialCentered = centerAt(DEFAULT_CENTER_X, DEFAULT_CENTER_Y, 1)
    }
  })
  if (viewportRef.value) resizeObserver.observe(viewportRef.value)
  loadSnapshot()
  timer = window.setInterval(() => {
    if (!unmounted) loadSnapshot()
  }, refreshInterval.value * 1000)
})

onUnmounted(() => {
  unmounted = true
  stopSnapshotPoll()
  resizeObserver?.disconnect()
})
</script>

<style scoped>
.situation-page { display: flex; flex-direction: column; gap: 16px; }
.page-header { display: flex; align-items: center; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.page-header h1 { margin: 0 0 4px; font-size: 22px; }
.page-header p, .updated-at { margin: 0; color: #777; }
.map-toolbar { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 10px; flex-wrap: wrap; }
.filter-group { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.zoom-label { min-width: 54px; color: #555; text-align: right; }
.cursor-coordinate { color: #1677ff; font-variant-numeric: tabular-nums; white-space: nowrap; }
.map-legend { color: #555; font-size: 13px; }
.map-legend span { display: inline-flex; align-items: center; gap: 5px; }
.legend-dot, .marker-dot { width: 11px; height: 11px; border-radius: 50%; display: inline-block; border: 2px solid white; box-shadow: 0 1px 4px #5558; }
.online .legend-dot, .legend-dot.online { background: #16a34a; }
.legend-dot.busy { background: #f59e0b; }
.legend-dot.offline { background: #8b9098; }
.map-viewport { position: relative; height: min(68vh, 760px); min-height: 420px; overflow: hidden; background: #e9edf2; border: 1px solid #d9d9d9; border-radius: 4px; cursor: grab; touch-action: none; }
.map-viewport.dragging { cursor: grabbing; }
.map-canvas { position: absolute; left: 0; top: 0; transform-origin: 0 0; user-select: none; }
.floorplan { display: block; width: 100%; height: 100%; object-fit: fill; pointer-events: none; }
.device-marker:hover { z-index: 7 !important; }
.reported-at-offline { color: #cf1322; font-weight: 600; }
.device-marker { position: absolute; z-index: 2; transform: translate(-50%, -50%); padding: 0; border: 0; background: transparent; cursor: pointer; white-space: nowrap; transition: left 0.55s linear, top 0.55s linear; }
.marker-dot { width: 14px; height: 14px; border-width: 2px; }
.marker-online .marker-dot { background: #16a34a; }
.marker-busy .marker-dot { background: #f59e0b; }
.marker-offline .marker-dot { background: #8b9098; }
.marker-label { display: block; margin-top: 2px; padding: 1px 4px; border-radius: 3px; color: #17202a; background: #ffffffdf; font-size: 11px; line-height: 1.25; }
.map-message, .empty-overlay { position: absolute; z-index: 3; left: 50%; top: 50%; transform: translate(-50%, -50%); padding: 10px 16px; color: #555; background: #fffE; border-radius: 4px; box-shadow: 0 1px 6px #0002; pointer-events: none; }
.empty-overlay { top: 24px; transform: translateX(-50%); }
.map-error { position: absolute; z-index: 4; left: 12px; right: 12px; top: 12px; }
.map-hint { margin-top: 8px; color: #777; font-size: 12px; }
.device-card :deep(.ant-card-head-title) { font-weight: 600; }
@media (max-width: 700px) { .map-viewport { min-height: 360px; height: 55vh; } .page-header { align-items: flex-start; } }
</style>
