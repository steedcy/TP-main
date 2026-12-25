<template>
  <section class="task-board">
    <header class="board-header">
      <div>
        <h2>任务协同看板（Leaflet-Geoman 室内矢量地图）</h2>
        <p>F2 航站楼空间态势 · 规划/风险/调度全链路实况、历史回溯与矢量地图编辑</p>
      </div>
      <a-space wrap>
        <a-radio-group v-model:value="mode" button-style="solid" size="small">
          <a-radio-button value="live">实况监控</a-radio-button>
          <a-radio-button value="playback">历史回溯</a-radio-button>
        </a-radio-group>
        <a-select
          v-model:value="selectedTaskId"
          style="width: 300px"
          show-search
          :filter-option="filterTaskOption"
          placeholder="选择要查看的任务"
          @change="handleSelectTask"
        >
          <a-select-option v-for="t in taskList" :key="t.id" :value="t.id">
            #{{ t.id }} · {{ t.taskCode }} · {{ statusLabel(t.status) }}
          </a-select-option>
        </a-select>
        <a-button v-if="isOperator" @click="spaceDrawerOpen = true">空间 POI 与区域管理</a-button>
        <a-button v-if="isOperator" type="primary" @click="quickModalOpen = true">发起位置感知任务</a-button>
        <a-button :loading="loading" @click="refreshAll">刷新</a-button>
      </a-space>
    </header>

    <a-alert
      v-if="pickPassengerMode"
      type="info"
      show-icon
      style="margin-bottom: 12px"
      message="请在地图上直接点击旅客当前所在位置（或点击任意 POI 点位）"
    >
      <template #action>
        <a-button size="small" @click="pickPassengerMode = false">取消</a-button>
      </template>
    </a-alert>

    <a-row :gutter="16">
      <!-- 左侧：Leaflet + Leaflet-Geoman 室内矢量地图 -->
      <a-col :xs="24" :lg="14">
        <a-card class="map-card" :body-style="{ padding: '12px' }">
          <div class="map-toolbar">
            <a-space wrap size="small">
              <a-button size="small" @click="mapEditorRef?.focusActiveArea()">聚焦活动区</a-button>
              <a-button size="small" @click="mapEditorRef?.fitAll()">查看全图</a-button>
              <a-button
                size="small"
                :type="pickPassengerMode ? 'primary' : 'default'"
                @click="pickPassengerMode = !pickPassengerMode"
              >
                {{ pickPassengerMode ? '点选旅客位置中…' : '地图点选旅客位置' }}
              </a-button>
              <a-button size="small" @click="handleExportGeoJson">导出 GeoJSON</a-button>
              <template v-if="isOperator">
                <a-tooltip title="导入 GeoJSON 文件以批量新增自定义 POI 点位与功能区域/走廊">
                  <a-button size="small" @click="triggerGeoJsonImport">导入 GeoJSON</a-button>
                </a-tooltip>
                <input
                  ref="geoJsonInputRef"
                  type="file"
                  accept=".json,.geojson"
                  style="display: none"
                  @change="handleImportGeoJson"
                />
              </template>
            </a-space>
            <a-space wrap size="small" style="margin-top: 6px;">
              <span style="font-size: 12px; color: #666;">图层：</span>
              <a-checkbox v-model:checked="showPois">POI 点位（{{ pois.length }}）</a-checkbox>
              <a-checkbox v-model:checked="showRegions">功能区域/走廊（{{ regions.length }}）</a-checkbox>
              <a-checkbox v-model:checked="showRoute">路线引导图</a-checkbox>
              <a-checkbox v-model:checked="showCollabLinks">设备协同连线</a-checkbox>
              <a-checkbox v-model:checked="showDeviceBubbles">地图对话气泡</a-checkbox>
              <span v-if="routeInfo.totalPixels > 0" class="route-badge">
                引导路径约 {{ routeInfo.totalPixels }} 像素（{{ routeStopNames.join(' → ') }}）
              </span>
            </a-space>
          </div>

          <IndoorMapEditor
            ref="mapEditorRef"
            :editable="isOperator"
            :pois="pois"
            :regions="regions"
            :devices="effectiveDevices"
            :passenger-point="effectivePassengerPoint"
            :route-points="routeInfo.points"
            :stop-points="routeStopPoints"
            :collab-edges="collabEdges"
            :active-device-step-map="activeDeviceStepMap"
            :step-bubbles="mapStepBubbles"
            :show-pois="showPois"
            :show-regions="showRegions"
            :show-route="showRoute"
            :show-collab-links="showCollabLinks"
            :show-device-bubbles="showDeviceBubbles"
            :pick-passenger-mode="pickPassengerMode"
            :disable-marker-transition="mode === 'playback'"
            @cursor-move="cursorPos = $event"
            @pick-passenger="handlePickPassenger"
            @poi-click="handlePoiClick"
            @create-poi="handleGeomanCreatePoi"
            @update-poi="handleGeomanUpdatePoi"
            @delete-poi="handleDeletePoi"
            @create-region="handleGeomanCreateRegion"
            @update-region="handleGeomanUpdateRegion"
            @delete-region="handleDeleteRegion"
          />

          <div class="map-footer">
            <span>指针坐标：{{ cursorPos ? `X ${cursorPos.x}, Y ${cursorPos.y}` : '—' }}</span>
            <span>左上角工具栏支持 Leaflet-Geoman 矢量标注、顶点吸附、拖拽编辑、擦除删除与 GeoJSON 互通</span>
          </div>
        </a-card>
      </a-col>

      <!-- 右侧：全链路决策流水线 + 回放控制 + 设备实时气泡视窗 -->
      <a-col :xs="24" :lg="10">
        <a-card size="small" style="margin-bottom: 12px">
          <div style="display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px;">
            <div>
              <strong>{{ currentTask?.taskCode || '未选择任务' }}</strong>
              <a-tag v-if="currentTask" :color="statusColor(currentTask.status)" style="margin-left: 8px">
                {{ statusLabel(currentTask.status) }}
              </a-tag>
              <a-tag v-if="mode === 'live' && isRunning(currentTask?.status)" color="processing">每 2 秒自动刷新</a-tag>
            </div>
            <a-space size="small">
              <a-button size="small" type="primary" @click="togglePlayback">
                {{ playbackPlaying ? '⏸ 暂停回放' : '▶ 分步回放' }}
              </a-button>
              <a-button size="small" @click="stepForwardPlayback">下一步</a-button>
              <a-button size="small" @click="resetPlayback">重置</a-button>
              <a-select v-model:value="playbackSpeed" size="small" style="width: 72px">
                <a-select-option :value="1">1倍速</a-select-option>
                <a-select-option :value="2">2倍速</a-select-option>
              </a-select>
            </a-space>
          </div>
          <div v-if="currentTask" style="margin-top: 8px; font-size: 12px; color: #555;">
            <b>任务目标：</b>{{ currentTask.taskGoal }}
          </div>
          <a-progress
            style="margin-top: 8px"
            :percent="stagePercent"
            :status="currentTask?.status === 'FAILED' ? 'exception' : stagePercent === 100 ? 'success' : 'active'"
            size="small"
          />
        </a-card>

        <a-card title="全链路规划与调度实况" size="small" style="margin-bottom: 12px">
          <a-steps direction="vertical" size="small" :current="visibleStageIndex">
            <a-step title="1. 目标理解与空间定位" :status="stageStatus(0)">
              <template #description>
                <div class="stage-desc">
                  <span>业务场景：<b>{{ translateTaskFamily(currentTask?.taskFamily) }}</b></span>
                  <span v-if="passengerBasePoint"> · 起点：{{ passengerBasePoint.label }}</span>
                  <span v-if="effectiveViaPoint"> · 途经：{{ effectiveViaPoint.label }}</span>
                  <span v-if="effectiveDestPoint"> · 目标：{{ effectiveDestPoint.label }}</span>
                </div>
              </template>
            </a-step>
            <a-step title="2. 规划上下文设备快照" :status="stageStatus(1)">
              <template #description>
                <div class="stage-desc">
                  可用资源快照：<b>{{ snapshotSummary }}</b>
                </div>
              </template>
            </a-step>
            <a-step title="3. 模型候选规划与三类校验" :status="stageStatus(2)">
              <template #description>
                <div class="stage-desc">
                  <template v-if="latestModelPlan">
                    模型生成方案第 {{ latestModelPlan.versionNo }} 版（共 {{ latestModelPlan.planSteps?.length || 0 }} 个步骤）·
                    校验结果：<a-tag :color="modelValidationPassed ? 'green' : 'red'">
                      {{ modelValidationPassed ? '校验通过' : '校验拦截' }}
                    </a-tag>
                    <div v-if="!modelValidationPassed && latestModelPlan.validationErrors?.length" style="color: #cf1322; margin-top: 2px;">
                      拦截原因：{{ latestModelPlan.validationErrors[0].description || latestModelPlan.validationErrors[0].reasonCode }}
                    </div>
                  </template>
                  <template v-else>尚未生成模型候选计划</template>
                </div>
              </template>
            </a-step>
            <a-step title="4. 监督风险判定与基线降级" :status="stageStatus(3)">
              <template #description>
                <div class="stage-desc">
                  <template v-if="activePlan">
                    当前生效方案：第 {{ activePlan.versionNo }} 版（{{ activePlan.source === 'BASELINE_TEMPLATE' ? '基线模板降级' : '自主规划执行' }}）·
                    风险等级：<a-tag :color="activePlan.riskLevel === 'HIGH' ? 'red' : 'green'">
                      {{ activePlan.riskLevel === 'HIGH' ? '高风险' : activePlan.riskLevel === 'LOW' ? '低风险' : '已降级保护' }}
                    </a-tag>
                    <div v-if="currentTask?.downgradeReason" style="color: #cf1322; margin-top: 2px;">
                      降级说明：{{ currentTask.downgradeReason }}
                    </div>
                  </template>
                  <template v-else>等待监督智能体判定</template>
                </div>
              </template>
            </a-step>
            <a-step title="5. 动态设备选型与协同执行" :status="stageStatus(4)">
              <template #description>
                <div class="stage-desc">
                  <div v-for="s in visibleSteps" :key="s.stepSeq" class="step-pill">
                    <span>第 {{ s.stepSeq }} 步：{{ capabilityLabel(s.capabilityType) }}</span>
                    <a-tag :color="stepTagColor(s.stepStatus)">{{ translateStepStatus(s.stepStatus) }}</a-tag>
                    <span style="color: #666;">执行设备：{{ s.deviceName || '未分配' }}</span>
                  </div>
                  <div v-if="!visibleSteps.length" style="color: #999;">尚未进入设备分派阶段</div>
                </div>
              </template>
            </a-step>
          </a-steps>
        </a-card>

        <a-card title="设备实时展示与执行气泡" size="small">
          <div v-if="!deviceBubbles.length" style="color: #999; font-size: 12px;">
            当前阶段暂无设备指令输出，提交任务或点击“过程回放”查看。
          </div>
          <div class="bubble-list">
            <div v-for="b in deviceBubbles" :key="`${b.stepSeq}-${b.agentCode}`" class="bubble-item">
              <div class="bubble-avatar">{{ b.icon }}</div>
              <div class="bubble-content">
                <div class="bubble-header">
                  <strong>{{ b.deviceLabel }}</strong>
                  <a-tag :color="stepTagColor(b.status)" size="small">{{ translateStepStatus(b.status) }}</a-tag>
                </div>
                <div class="bubble-text">
                  <div v-if="b.commandText"><b>下发指令：</b>{{ b.commandText }}</div>
                  <div v-if="b.feedbackText" style="color: #389e0d; margin-top: 2px;"><b>设备回执：</b>{{ b.feedbackText }}</div>
                </div>
              </div>
            </div>
          </div>
        </a-card>
      </a-col>
    </a-row>

    <!-- 空间 POI 与区域管理抽屉（仅运行操作员） -->
    <a-drawer v-model:open="spaceDrawerOpen" title="空间 POI 与功能区域/走廊管理" width="580">
      <a-tabs>
        <a-tab-pane key="pois" tab="POI 点位管理">
          <div style="display: flex; justify-content: space-between; margin-bottom: 12px; flex-wrap: wrap; gap: 8px;">
            <a-space>
              <a-button type="primary" size="small" @click="openPoiModal(null)">新增 POI</a-button>
              <a-button size="small" :loading="syncingScanners" @click="handleSyncScanners">同步行李测量仿真体坐标</a-button>
            </a-space>
            <a-select v-model:value="poiCategoryFilter" size="small" style="width: 180px" allow-clear placeholder="按类型筛选">
              <a-select-option v-for="c in POI_CATEGORIES" :key="c.key" :value="c.key">{{ c.label }}</a-select-option>
            </a-select>
          </div>
          <a-table :data-source="filteredPois" :pagination="{ pageSize: 8 }" size="small" row-key="poiCode">
            <a-table-column title="名称" data-index="poiName" key="poiName" />
            <a-table-column title="类型" key="category">
              <template #default="{ record }">
                <a-tag :color="poiColor(record.category)">{{ poiCategoryLabel(record.category) }}</a-tag>
              </template>
            </a-table-column>
            <a-table-column title="坐标 (X, Y)" key="coords">
              <template #default="{ record }">{{ Math.round(record.x) }}, {{ Math.round(record.y) }}</template>
            </a-table-column>
            <a-table-column title="操作" key="actions" width="120">
              <template #default="{ record }">
                <a-space size="small">
                  <a-button type="link" size="small" style="padding: 0" @click="openPoiModal(record)">编辑</a-button>
                  <a-popconfirm v-if="record.id" title="确认删除该 POI？" @confirm="handleDeletePoi(record.id)">
                    <a-button type="link" size="small" danger style="padding: 0">删除</a-button>
                  </a-popconfirm>
                </a-space>
              </template>
            </a-table-column>
          </a-table>
        </a-tab-pane>

        <a-tab-pane key="regions" tab="功能区域与走廊">
          <p style="font-size: 12px; color: #666; margin-bottom: 12px;">
            请使用地图左上角 Leaflet-Geoman 工具栏直接绘制多边形/折线、拖拽修改顶点或使用橡皮擦删除。
          </p>
          <a-table :data-source="regions" :pagination="false" size="small" row-key="id">
            <a-table-column title="区域名称" data-index="regionName" key="regionName" />
            <a-table-column title="类型" key="regionType">
              <template #default="{ record }">
                <a-tag :color="({ ISOLATED_ZONE: 'purple', CHECKIN_HALL: 'green', SECURITY_AREA: 'blue', SHOP_BLOCK: 'default', CORRIDOR: 'cyan' })[record.regionType] || 'default'">
                  {{ ({ ISOLATED_ZONE: '候机区', CHECKIN_HALL: '值机区', SECURITY_AREA: '安全检查', SHOP_BLOCK: '商铺/设施（不可通行）', CORRIDOR: '通行走廊' })[record.regionType] || record.regionType }}
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="操作" key="actions" width="80">
              <template #default="{ record }">
                <a-popconfirm title="确认删除该区域？" @confirm="handleDeleteRegion(record.id)">
                  <a-button type="link" size="small" danger style="padding: 0">删除</a-button>
                </a-popconfirm>
              </template>
            </a-table-column>
          </a-table>
        </a-tab-pane>
      </a-tabs>
    </a-drawer>

    <!-- 新增/编辑 POI 弹窗 -->
    <a-modal v-model:open="poiModalOpen" :title="poiForm.id ? '编辑 POI 点位' : '新增 POI 点位'" @ok="handleSavePoi">
      <a-form layout="vertical">
        <a-form-item label="POI 编码（唯一标识）">
          <a-input v-model:value="poiForm.poiCode" :disabled="Boolean(poiForm.id)" placeholder="例如 GATE_A08 或 母婴室01" />
        </a-form-item>
        <a-form-item label="POI 中文名称">
          <a-input v-model:value="poiForm.poiName" placeholder="例如 登机口 A08 或 2号母婴室" />
        </a-form-item>
        <a-form-item label="POI 类型">
          <a-select v-model:value="poiForm.category" @change="handlePoiCategoryChange">
            <a-select-option v-for="c in POI_CATEGORIES" :key="c.key" :value="c.key">{{ c.label }}</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item v-if="poiForm.category === 'MEASURE'" label="关联行李测量仿真体（选择后自动填入其坐标）">
          <a-select v-model:value="poiForm.linkedDeviceCode" allow-clear @change="handleScannerDeviceSelect">
            <a-select-option v-for="d in scannerDevices" :key="d.deviceCode" :value="d.deviceCode">
              {{ d.deviceName }} ({{ d.deviceCode }})
            </a-select-option>
          </a-select>
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="X 坐标（像素）"><a-input-number v-model:value="poiForm.x" style="width: 100%" /></a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="Y 坐标（像素）"><a-input-number v-model:value="poiForm.y" style="width: 100%" /></a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="所属区域（可选）">
          <a-input v-model:value="poiForm.zone" placeholder="如 候机隔离区 / 值机办理区" />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 保存 Geoman 绘制区域弹窗 -->
    <a-modal v-model:open="regionModalOpen" title="保存矢量绘制区域" @ok="handleSaveRegion">
      <a-form layout="vertical">
        <a-form-item label="区域类型">
          <a-select v-model:value="regionForm.regionType">
            <a-select-option v-if="regionForm.regionType === 'CORRIDOR'" value="CORRIDOR">通行走廊（贯穿登机口通道）</a-select-option>
            <template v-else>
              <a-select-option value="ISOLATED_ZONE">安检后候机隔离区</a-select-option>
              <a-select-option value="CHECKIN_HALL">值机与行李托运办理区</a-select-option>
              <a-select-option value="SECURITY_AREA">安全检查（可通行）</a-select-option>
              <a-select-option value="SHOP_BLOCK">商铺/设施区域（不可通行）</a-select-option>
            </template>
          </a-select>
        </a-form-item>
        <a-form-item label="区域名称">
          <a-input v-model:value="regionForm.regionName" placeholder="如：T2候机隔离区 / A指廊主走廊" />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 发起位置感知任务弹窗 -->
    <a-modal
      v-model:open="quickModalOpen"
      title="发起空间协同演示任务"
      :confirm-loading="quickSubmitting"
      @ok="handleQuickSubmit"
    >
      <a-form layout="vertical">
        <a-form-item label="任务场景">
          <a-select v-model:value="quickForm.scenario">
            <a-select-option value="SPECIAL_PASSENGER_SERVICE">特殊旅客协同服务（支持经安检至登机口/设施）</a-select-option>
            <a-select-option value="FLIGHT_CHANGE_RESPONSE">航班变更发布与多渠道引导</a-select-option>
            <a-select-option value="OVERSIZE_BAGGAGE_HANDLING">行李测量与超规专柜引导</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="旅客 / 事发当前位置（也可先在地图点选）">
          <a-select v-model:value="quickForm.origin" show-search allow-clear placeholder="选择预设点位或直接填写下方坐标" @change="handleQuickOriginChange">
            <a-select-option v-for="p in pois" :key="p.poiCode" :value="p.poiCode">
              {{ p.poiName }} ({{ Math.round(p.x) }}, {{ Math.round(p.y) }})
            </a-select-option>
          </a-select>
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="旅客初始 X 坐标（默认 1036）"><a-input-number v-model:value="quickForm.passengerX" style="width: 100%" /></a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="旅客初始 Y 坐标（默认 3070）"><a-input-number v-model:value="quickForm.passengerY" style="width: 100%" /></a-form-item>
          </a-col>
        </a-row>
        <a-form-item v-if="quickForm.scenario === 'SPECIAL_PASSENGER_SERVICE'" label="途经安检通道（用于路线引导图，可选）">
          <a-select v-model:value="quickForm.viaSecurity" allow-clear placeholder="不选则直达目的地">
            <a-select-option v-for="p in securityPois" :key="p.poiCode" :value="p.poiCode">{{ p.poiName }}</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="目标登机口 / 专柜 / 商铺或设施">
          <a-select v-model:value="quickForm.destination" show-search>
            <a-select-option v-for="p in destPois" :key="p.poiCode" :value="p.poiCode">
              {{ p.poiName }} ({{ Math.round(p.x) }}, {{ Math.round(p.y) }})
            </a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item v-if="quickForm.scenario === 'SPECIAL_PASSENGER_SERVICE'" label="协助类型">
          <a-select v-model:value="quickForm.assistanceType">
            <a-select-option value="轮椅陪同">轮椅陪同</a-select-option>
            <a-select-option value="视障引导">视障引导</a-select-option>
            <a-select-option value="无陪儿童">无陪儿童</a-select-option>
          </a-select>
        </a-form-item>
      </a-form>
    </a-modal>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { message } from 'ant-design-vue'
import { useAuthStore } from '../../store/auth'
import request from '../../api/request'
import IndoorMapEditor from '../../components/IndoorMapEditor.vue'
import {
  createMapRegion,
  createPoi,
  deleteMapRegion,
  deletePoi,
  getContextSnapshots,
  getMapLayout,
  getPlanVersions,
  getStepAssignments,
  getTask,
  getTaskBoardCommands,
  getTaskEvents,
  listTasks,
  submitTask,
  syncScannerPois,
  updateMapRegion,
  updatePoi
} from '../../api/task'
import {
  DEFAULT_TERMINAL_POIS,
  POI_CATEGORIES,
  computeTerminalRoute,
  formatReadableCommand,
  formatReadableFeedback,
  nearestPoi,
  resolveLocation,
  translateStepStatus,
  translateTaskFamily
} from '../../utils/terminalMap'
import { resolvePoiDisplayName } from '../../constants/taskDisplay'

const route = useRoute()
const authStore = useAuthStore()
const isOperator = computed(() => authStore.role === 'OPERATOR')

const mapEditorRef = ref(null)
const geoJsonInputRef = ref(null)
const mode = ref('live')
const loading = ref(false)
const taskList = ref([])
const selectedTaskId = ref(null)
const currentTask = ref(null)
const planVersions = ref([])
const contextSnapshots = ref([])
const stepAssignments = ref([])
const taskCommands = ref([])
const devices = ref([])

const pois = ref([...DEFAULT_TERMINAL_POIS])
const regions = ref([])
const cursorPos = ref(null)
const pickPassengerMode = ref(false)
const manualPassengerPoint = ref(null)

const showPois = ref(true)
const showRegions = ref(true)
const showRoute = ref(true)
const showCollabLinks = ref(true)
const showDeviceBubbles = ref(true)

const spaceDrawerOpen = ref(false)
const poiCategoryFilter = ref(undefined)
const syncingScanners = ref(false)
const poiModalOpen = ref(false)
const poiForm = reactive({
  id: null,
  poiCode: '',
  poiName: '',
  category: 'GATE',
  x: 600,
  y: 4200,
  zone: '',
  linkedDeviceCode: null
})

const regionModalOpen = ref(false)
const regionForm = reactive({
  regionType: 'ISOLATED_ZONE',
  regionName: '',
  points: []
})

const playbackPlaying = ref(false)
const playbackSpeed = ref(1)
const playbackStep = ref(5)
const playbackPhase = ref('DONE') // 'STAGE' | 'BUBBLE' | 'APPROACH' | 'MOVE' | 'DWELL' | 'RETURN' | 'DONE'
const playbackPhaseElapsedMs = ref(0)
const liveBubbleFirstSeen = reactive({})
const liveNow = ref(Date.now())
let liveTimer = null
let playbackRafId = null
let playbackLastTs = 0
let playbackSingleStep = false

const quickModalOpen = ref(false)
const quickSubmitting = ref(false)
const quickForm = reactive({
  scenario: 'SPECIAL_PASSENGER_SERVICE',
  origin: '',
  passengerX: 1036,
  passengerY: 480,
  viaSecurity: 'SECURITY_MAIN',
  destination: 'GATE_04',
  assistanceType: '轮椅陪同'
})

const filteredPois = computed(() =>
  poiCategoryFilter.value ? pois.value.filter(p => p.category === poiCategoryFilter.value) : pois.value
)
const scannerDevices = computed(() =>
  devices.value.filter(d => (d.simulatedDeviceType || d.deviceTypeCode) === 'BAGGAGE_SCANNER')
)
const securityPois = computed(() => pois.value.filter(p => p.category === 'SECURITY'))
const destPois = computed(() =>
  pois.value.filter(p => ['GATE', 'BAGGAGE', 'SHOP', 'FACILITY', 'SERVICE'].includes(p.category))
)

const sceneParamsObj = computed(() => {
  const raw = currentTask.value?.sceneParams
  if (!raw) return {}
  if (typeof raw === 'string') {
    try { return JSON.parse(raw) } catch { return {} }
  }
  return raw
})

const passengerBasePoint = computed(() => {
  if (manualPassengerPoint.value) return manualPassengerPoint.value
  const sp = sceneParamsObj.value
  const parsed = currentTask.value?.goalParsingResult || {}
  const cand = sp.origin || sp.baggageLocation || parsed.origin
  const hasCoord = sp.passengerX !== null && sp.passengerX !== undefined && sp.passengerX !== ''
    && sp.passengerY !== null && sp.passengerY !== undefined && sp.passengerY !== ''
    && Number.isFinite(Number(sp.passengerX)) && Number.isFinite(Number(sp.passengerY))
  if (hasCoord) {
    const px = Number(sp.passengerX)
    const py = Number(sp.passengerY)
    const resolved = cand ? resolveLocation(cand, pois.value, devices.value) : null
    const label = resolved?.label
      || (cand ? resolvePoiDisplayName(cand, pois.value) : `坐标 (${px}, ${py})`)
    return { x: px, y: py, label }
  }
  return resolveLocation(cand, pois.value, devices.value) || { x: 1036, y: 480, label: '旅客初始位置 (1036, 480)' }
})

const passengerPickedUp = ref(false)
watch(() => currentTask.value?.id, () => {
  passengerPickedUp.value = false
})

const effectivePassengerPoint = computed(() => {
  const basePoint = passengerBasePoint.value

  if (mode.value === 'live' && currentTask.value) {
    const hasEscortStep = mergedSteps.value.some(s => s.capabilityType === 'CAP_ESCORT')
    const isEscortOrNav = (s) => {
      if (s.capabilityType === 'CAP_ESCORT') return true
      return s.capabilityType === 'CAP_NAVIGATION' && !hasEscortStep && (
        currentTask.value?.taskFamily === 'OVERSIZE_BAGGAGE_HANDLING'
        || currentTask.value?.taskFamily === 'FLIGHT_CHANGE_RESPONSE'
        || currentTask.value?.taskFamily === 'GENERAL_SERVICE'
      )
    }
    const escortSteps = mergedSteps.value.filter(isEscortOrNav)
    const activeEscort = escortSteps.find(s => s.stepStatus === 'EXECUTING')
    const completedEscorts = escortSteps.filter(s => s.stepStatus === 'COMPLETED')

    const robotAgentCode = activeEscort?.deviceAgentCode || activeEscort?.agentCode
    if (robotAgentCode) {
      const robot = devices.value.find(d => d.agentId === robotAgentCode || d.deviceCode === robotAgentCode)
      if (robot?.location && Number.isFinite(Number(robot.location.x)) && Number.isFinite(Number(robot.location.y))) {
        const rx = Number(robot.location.x)
        const ry = Number(robot.location.y)
        const arrivedAtOrigin = Math.hypot(rx - basePoint.x, ry - basePoint.y) <= 35
        if (completedEscorts.length > 0 || arrivedAtOrigin) {
          passengerPickedUp.value = true
        }
        if (!passengerPickedUp.value) {
          return { ...basePoint, label: '等待机器人前来会合' }
        }
        // 实时模式下将机器人投影到当前蓝色规划折线上，旅客落后约 26px 紧贴折线同步行进
        const legIdx = Math.min(Math.max(0, routeLegs.value.length - 1), completedEscorts.length)
        const legPts = routeLegs.value[legIdx] || routeInfo.value?.points || []
        if (legPts.length >= 2) {
          const sRob = projectDistOnPolyline(legPts, rx, ry)
          const pt = samplePolylineByDist(legPts, Math.max(0, sRob - 26))
          return {
            x: pt.x,
            y: pt.y,
            label: `${robot.deviceName || '机器人'}陪同移动中`
          }
        }
        return {
          x: rx - 20,
          y: ry + 10,
          label: `${robot.deviceName || '机器人'}陪同移动中`
        }
      }
    }

    if (escortSteps.length > 0 && completedEscorts.length === escortSteps.length && effectiveDestPoint.value) {
      return {
        x: effectiveDestPoint.value.x,
        y: effectiveDestPoint.value.y,
        label: `已到达 ${effectiveDestPoint.value.label || '目标点位'}`
      }
    }
    if (completedEscorts.length > 0) {
      const lastDone = completedEscorts[completedEscorts.length - 1]
      const viaLoc = resolveLocation(lastDone.inputParams?.targetLocation, pois.value, devices.value) || effectiveViaPoint.value
      if (viaLoc) {
        return {
          x: viaLoc.x,
          y: viaLoc.y,
          label: `已到达 ${viaLoc.label || '途经点位'}`
        }
      }
    }
  } else if (mode.value === 'playback' && currentTask.value && playbackStep.value >= 5) {
    const robotSteps = mergedSteps.value
      .map((s, idx) => (s.capabilityType === 'CAP_ESCORT' || s.capabilityType === 'CAP_NAVIGATION' ? { s, idx } : null))
      .filter(Boolean)
    if (robotSteps.length === 0) return basePoint

    const returnFrame = 5 + mergedSteps.value.length
    if (playbackStep.value >= returnFrame || playbackPhase.value === 'RETURN' || playbackPhase.value === 'DONE') {
      const dest = effectiveDestPoint.value
      return dest ? { x: dest.x, y: dest.y, label: `已到达 ${dest.label || '目标点位'}` } : basePoint
    }

    const activeIdx = Math.min(mergedSteps.value.length - 1, playbackStep.value - 5)
    const activeStep = mergedSteps.value[activeIdx]
    const legs = routeLegs.value

    // 若当前步骤仅是机器人赴起点会合（如特殊旅客步骤3），旅客停留在起点等待
    if (isPickupNavStep(activeStep, activeIdx)) {
      return {
        x: basePoint.x,
        y: basePoint.y,
        label: playbackPhase.value === 'DWELL' ? '机器人已到达会合点' : '等待机器人前来会合'
      }
    }

    const moveIndices = robotSteps
      .filter(({ s, idx }) => !isPickupNavStep(s, idx))
      .map(({ idx }) => idx)
    const movePos = moveIndices.indexOf(activeIdx)

    if (movePos >= 0 && legs.length > 0) {
      const legPts = legs[Math.min(movePos, legs.length - 1)] || routeInfo.value?.points || []
      if (legPts.length >= 2) {
        if (playbackPhase.value === 'BUBBLE' || playbackPhase.value === 'APPROACH') {
          const startPt = legPts[0]
          return {
            x: startPt.x,
            y: startPt.y,
            label: movePos === 0 ? '等待机器人前来会合' : `在 ${startPt.label || '途经点位'} 等待继续陪同`
          }
        }
        if (playbackPhase.value === 'DWELL') {
          const endPt = legPts[legPts.length - 1]
          return {
            x: endPt.x,
            y: endPt.y,
            label: `已到达 ${endPt.label || '目标点位'}`
          }
        }
        if (playbackPhase.value === 'MOVE') {
          const legLen = polylineLength(legPts)
          const duration = Math.max(3000, legLen * 5.5)
          const t = Math.max(0, Math.min(1, playbackPhaseElapsedMs.value / duration))
          const pt = samplePolylineByDist(legPts, t * legLen)
          return { x: pt.x, y: pt.y, label: '沿规划路线陪同移动中' }
        }
      }
    }

    const completedMoves = moveIndices.filter(idx => idx < activeIdx).length
    if (completedMoves > 0 && legs.length > 0) {
      const legPts = legs[Math.min(completedMoves - 1, legs.length - 1)]
      const endPt = legPts[legPts.length - 1]
      return { x: endPt.x, y: endPt.y, label: `已到达 ${endPt.label || '途经点位'}` }
    }
  }
  return basePoint
})

function isPickupNavStep(step, stepIdx) {
  if (!step || step.capabilityType !== 'CAP_NAVIGATION') return false
  const hasLaterRobotStep = mergedSteps.value.slice(stepIdx + 1).some(
    s => s.capabilityType === 'CAP_ESCORT' || s.capabilityType === 'CAP_NAVIGATION'
  )
  if (!hasLaterRobotStep) return false
  const target = resolveLocation(step.inputParams?.targetLocation, pois.value, devices.value)
  const base = passengerBasePoint.value
  if (!target || !base) return false
  return Math.hypot(target.x - base.x, target.y - base.y) <= 35
}

function polylineLength(points) {
  if (!points || points.length < 2) return 0
  let total = 0
  for (let i = 1; i < points.length; i++) {
    total += Math.hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
  }
  return total
}

function samplePolylineByDist(points, dist) {
  if (!points || points.length === 0) return { x: 0, y: 0 }
  if (dist <= 0 || points.length === 1) return { x: Number(points[0].x), y: Number(points[0].y) }
  let remain = dist
  for (let i = 1; i < points.length; i++) {
    const seg = Math.hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
    if (remain <= seg || i === points.length - 1) {
      const t = seg > 0 ? Math.min(1, remain / seg) : 0
      return {
        x: Math.round((points[i - 1].x + (points[i].x - points[i - 1].x) * t) * 10) / 10,
        y: Math.round((points[i - 1].y + (points[i].y - points[i - 1].y) * t) * 10) / 10
      }
    }
    remain -= seg
  }
  const last = points[points.length - 1]
  return { x: Number(last.x), y: Number(last.y) }
}

function projectDistOnPolyline(points, px, py) {
  if (!points || points.length < 2) return 0
  let bestDistSq = Infinity
  let bestArc = 0
  let acc = 0
  for (let i = 1; i < points.length; i++) {
    const ax = points[i - 1].x, ay = points[i - 1].y
    const bx = points[i].x, by = points[i].y
    const dx = bx - ax, dy = by - ay
    const lenSq = dx * dx + dy * dy
    const segLen = Math.sqrt(lenSq)
    let t = lenSq > 0 ? ((px - ax) * dx + (py - ay) * dy) / lenSq : 0
    t = Math.max(0, Math.min(1, t))
    const cx = ax + dx * t, cy = ay + dy * t
    const dSq = (px - cx) * (px - cx) + (py - cy) * (py - cy)
    if (dSq < bestDistSq) {
      bestDistSq = dSq
      bestArc = acc + segLen * t
    }
    acc += segLen
  }
  return bestArc
}

function buildApproachPath(robotDevice, basePoint) {
  if (!robotDevice?.location || !basePoint) return []
  const start = { x: Number(robotDevice.location.x), y: Number(robotDevice.location.y) }
  if (!Number.isFinite(start.x) || !Number.isFinite(start.y)) return []
  if (Math.hypot(start.x - basePoint.x, start.y - basePoint.y) <= 15) return [basePoint]
  return computeTerminalRoute([start, basePoint], regions.value).points
}

const effectiveDevices = computed(() => {
  if (mode.value === 'live' && currentTask.value) {
    const escortSteps = mergedSteps.value.filter(s => s.capabilityType === 'CAP_ESCORT' || s.capabilityType === 'CAP_NAVIGATION')
    const activeEscort = escortSteps.find(s => s.stepStatus === 'EXECUTING')
    const completedEscorts = escortSteps.filter(s => s.stepStatus === 'COMPLETED')
    const robotAgentCode = activeEscort?.deviceAgentCode || activeEscort?.agentCode
    if (robotAgentCode && passengerPickedUp.value) {
      const legIdx = Math.min(Math.max(0, routeLegs.value.length - 1), completedEscorts.length)
      const legPts = routeLegs.value[legIdx] || routeInfo.value?.points || []
      if (legPts.length >= 2) {
        return devices.value.map(d => {
          if (d.agentId !== robotAgentCode && d.deviceCode !== robotAgentCode) return d
          const rx = Number(d.location?.x)
          const ry = Number(d.location?.y)
          if (!Number.isFinite(rx) || !Number.isFinite(ry)) return d
          const sRob = projectDistOnPolyline(legPts, rx, ry)
          const pt = samplePolylineByDist(legPts, sRob)
          return { ...d, location: { ...(d.location || {}), x: pt.x, y: pt.y } }
        })
      }
    }
    return devices.value
  }
  if (mode.value !== 'playback' || !currentTask.value || playbackStep.value < 5) {
    return devices.value
  }
  const escortIndices = mergedSteps.value
    .map((s, idx) => (s.capabilityType === 'CAP_ESCORT' || s.capabilityType === 'CAP_NAVIGATION' ? idx : -1))
    .filter(idx => idx >= 0)
  if (escortIndices.length === 0) return devices.value

  const activeIdx = Math.min(mergedSteps.value.length - 1, playbackStep.value - 5)
  const firstEscortStep = mergedSteps.value[escortIndices[0]]
  const curStep = mergedSteps.value[activeIdx]
  const robotAgentCode = curStep?.deviceAgentCode || curStep?.agentCode
    || firstEscortStep?.deviceAgentCode || firstEscortStep?.agentCode
  if (!robotAgentCode) return devices.value

  const legs = routeLegs.value
  const fullRoute = routeInfo.value?.points || []
  const basePoint = passengerBasePoint.value
  const returnFrame = 5 + mergedSteps.value.length

  return devices.value.map(d => {
    if (d.agentId !== robotAgentCode && d.deviceCode !== robotAgentCode) return d

    const approachPts = buildApproachPath(d, basePoint)
    const defaultPos = { x: Number(d.location?.x ?? 0), y: Number(d.location?.y ?? 0) }

    // 全部结束：机器人已回到默认待命点
    if (playbackPhase.value === 'DONE') {
      return d
    }

    // 返程阶段：沿完整路径原路返回至默认待命点
    if (playbackStep.value >= returnFrame || playbackPhase.value === 'RETURN') {
      const revRoute = [...fullRoute].reverse()
      const revApproach = [...approachPts].reverse()
      const returnPts = [...revRoute, ...revApproach.slice(1)]
      if (returnPts.length >= 2) {
        const len = polylineLength(returnPts)
        const duration = Math.max(3000, len * 4.5)
        const t = Math.max(0, Math.min(1, playbackPhaseElapsedMs.value / duration))
        const pt = samplePolylineByDist(returnPts, t * len)
        return { ...d, location: { ...(d.location || {}), x: pt.x, y: pt.y } }
      }
      return d
    }

    const pickupStep = isPickupNavStep(curStep, activeIdx)
    if (pickupStep) {
      if (playbackPhase.value === 'BUBBLE') {
        return { ...d, location: { ...(d.location || {}), x: defaultPos.x, y: defaultPos.y } }
      }
      if (playbackPhase.value === 'APPROACH' && approachPts.length >= 2) {
        const len = polylineLength(approachPts)
        const duration = Math.max(1800, len * 5)
        const t = Math.max(0, Math.min(1, playbackPhaseElapsedMs.value / duration))
        const pt = samplePolylineByDist(approachPts, t * len)
        return { ...d, location: { ...(d.location || {}), x: pt.x, y: pt.y } }
      }
      return { ...d, location: { ...(d.location || {}), x: basePoint.x, y: basePoint.y } }
    }

    const moveIndices = escortIndices.filter(idx => !isPickupNavStep(mergedSteps.value[idx], idx))
    const movePos = moveIndices.indexOf(activeIdx)
    const hasPriorPickup = escortIndices.some(idx => idx < activeIdx && isPickupNavStep(mergedSteps.value[idx], idx))
    if (movePos < 0 || legs.length === 0) return d
    const legPts = legs[Math.min(movePos, legs.length - 1)] || fullRoute
    if (legPts.length < 2) return d

    if (playbackPhase.value === 'BUBBLE') {
      if (movePos === 0 && !hasPriorPickup) {
        // 第1步展示气泡期间，机器人仍在默认待命点准备出发
        return { ...d, location: { ...(d.location || {}), x: defaultPos.x, y: defaultPos.y } }
      }
      const startPt = legPts[0]
      return { ...d, location: { ...(d.location || {}), x: startPt.x, y: startPt.y } }
    }

    if (playbackPhase.value === 'APPROACH' && movePos === 0 && !hasPriorPickup && approachPts.length >= 2) {
      const len = polylineLength(approachPts)
      const duration = Math.max(1800, len * 5)
      const t = Math.max(0, Math.min(1, playbackPhaseElapsedMs.value / duration))
      const pt = samplePolylineByDist(approachPts, t * len)
      return { ...d, location: { ...(d.location || {}), x: pt.x, y: pt.y } }
    }

    if (playbackPhase.value === 'DWELL') {
      const endPt = legPts[legPts.length - 1]
      return { ...d, location: { ...(d.location || {}), x: endPt.x, y: endPt.y } }
    }

    if (playbackPhase.value === 'MOVE') {
      const legLen = polylineLength(legPts)
      const duration = Math.max(3000, legLen * 5.5)
      const t = Math.max(0, Math.min(1, playbackPhaseElapsedMs.value / duration))
      // 机器人严格贴合蓝色折线，且领先旅客约 26px
      const pt = samplePolylineByDist(legPts, Math.min(legLen, t * legLen + 26))
      return { ...d, location: { ...(d.location || {}), x: pt.x, y: pt.y } }
    }

    return d
  })
})

const effectiveViaPoint = computed(() => {
  const sp = sceneParamsObj.value
  let via = sp.viaSecurity || sp.intermediateDestination || (mode.value === 'live' && quickForm.viaSecurity)
  if (!via) {
    const escortNavSteps = mergedSteps.value.filter(s => s.capabilityType === 'CAP_ESCORT' || s.capabilityType === 'CAP_NAVIGATION')
    if (escortNavSteps.length >= 2) {
      const firstTarget = escortNavSteps[0]?.inputParams?.targetLocation
      const destCode = sp.destination || sp.targetCounter || sp.newGate || currentTask.value?.goalParsingResult?.destination
      if (firstTarget && firstTarget !== destCode) via = firstTarget
    }
  }
  const resolved = via ? resolveLocation(via, pois.value, devices.value) : null
  if (!resolved) return null
  const base = passengerBasePoint.value
  const dest = effectiveDestPoint.value
  if (base && Math.hypot(resolved.x - base.x, resolved.y - base.y) <= 25) return null
  if (dest && Math.hypot(resolved.x - dest.x, resolved.y - dest.y) <= 25) return null
  return resolved
})

const effectiveDestPoint = computed(() => {
  const sp = sceneParamsObj.value
  const parsed = currentTask.value?.goalParsingResult || {}
  const cand = sp.destination || sp.targetCounter || sp.newGate || parsed.destination
  return resolveLocation(cand, pois.value, devices.value) || resolveLocation('GATE_04', pois.value, devices.value)
})

const routeInfo = computed(() => {
  const stops = [passengerBasePoint.value, effectiveViaPoint.value, effectiveDestPoint.value].filter(Boolean)
  return computeTerminalRoute(stops, regions.value)
})

const routeStopPoints = computed(() =>
  [passengerBasePoint.value, effectiveViaPoint.value, effectiveDestPoint.value].filter(Boolean)
)
const routeStopNames = computed(() => routeStopPoints.value.map(p => p.label || '点位'))

const routeLegs = computed(() => {
  const stops = routeStopPoints.value
  if (stops.length < 2) return []
  const legs = []
  for (let i = 0; i < stops.length - 1; i++) {
    legs.push(computeTerminalRoute([stops[i], stops[i + 1]], regions.value).points)
  }
  return legs
})

const hasRobotSteps = computed(() =>
  mergedSteps.value.some(s => s.capabilityType === 'CAP_ESCORT' || s.capabilityType === 'CAP_NAVIGATION')
)

const totalPlaybackFrames = computed(() => 4 + mergedSteps.value.length + (hasRobotSteps.value ? 1 : 0))

const visibleStageIndex = computed(() => {
  if (mode.value === 'playback') return Math.min(4, playbackStep.value)
  if (!currentTask.value) return 0
  if (stepAssignments.value.length) return 4
  if (planVersions.value.length) return 3
  if (contextSnapshots.value.length) return 1
  return 0
})

const stagePercent = computed(() => {
  if (mode.value === 'playback') {
    return Math.min(100, Math.round((playbackStep.value / Math.max(1, totalPlaybackFrames.value)) * 100))
  }
  return Math.min(100, Math.round((visibleStageIndex.value / 4) * 100))
})

const latestModelPlan = computed(() =>
  [...planVersions.value].reverse().find(p => p.source !== 'BASELINE_TEMPLATE') || null
)

const modelValidationPassed = computed(() => {
  const pv = latestModelPlan.value
  if (!pv) return false
  if (pv.validationErrors?.length) return false
  return pv.structureCheckResult !== 'FAIL' && pv.capabilityCheckResult !== 'FAIL' && pv.constraintCheckResult !== 'FAIL'
})
const activePlan = computed(() => {
  const id = currentTask.value?.currentPlanVersionId
  return planVersions.value.find(p => p.id === id) || planVersions.value[planVersions.value.length - 1] || null
})
const snapshotSummary = computed(() => {
  const snap = contextSnapshots.value[contextSnapshots.value.length - 1]
  if (!snap) return `当前在线设备 ${devices.value.filter(d => d.onlineStatus === 'ONLINE').length} 台`
  return `上下文快照 #${snap.id}（已采集中枢与设备实时状态）`
})

const mergedSteps = computed(() => {
  const planSteps = activePlan.value?.planSteps || []
  const cmdMap = new Map()
  for (const c of taskCommands.value) cmdMap.set(c.stepSeq, c)
  const devMap = new Map()
  for (const d of devices.value) {
    if (d.agentId) devMap.set(d.agentId, d)
  }
  return stepAssignments.value.map(s => {
    const pStep = planSteps.find(ps => ps.stepSeq === s.stepSeq) || {}
    const cmd = cmdMap.get(s.stepSeq) || {}
    const dev = devMap.get(s.deviceAgentCode) || {}
    return {
      ...s,
      capabilityType: cmd.capabilityType || pStep.capabilityType || s.outputParams?.capabilityType,
      deviceName: dev.deviceName,
      deviceType: dev.simulatedDeviceType || dev.deviceTypeCode,
      inputParams: cmd.inputParams || pStep.inputParams || {}
    }
  })
})

const visibleSteps = computed(() => {
  if (mode.value === 'live') return mergedSteps.value
  if (playbackStep.value < 5) return []
  const count = Math.min(mergedSteps.value.length, playbackStep.value - 4)
  return mergedSteps.value.slice(0, count).map((s, idx) => {
    const isCurrentPlayback = mode.value === 'playback'
      && playbackStep.value < 5 + mergedSteps.value.length
      && playbackPhase.value !== 'DONE'
      && idx === count - 1
    return {
      ...s,
      isActive: isCurrentPlayback,
      stepStatus: isCurrentPlayback ? 'EXECUTING' : s.stepStatus
    }
  })
})

const activeDeviceStepMap = computed(() => {
  const map = {}
  for (const s of visibleSteps.value) {
    if (s.deviceAgentCode && (s.isActive || s.stepStatus === 'DISPATCHED' || s.stepStatus === 'EXECUTING')) {
      map[s.deviceAgentCode] = s.stepSeq
    }
  }
  return map
})

const collabEdges = computed(() => {
  const dest = effectiveDestPoint.value
  if (!dest) return []
  const edges = []
  for (const s of visibleSteps.value) {
    const dev = devices.value.find(d => d.agentId === s.deviceAgentCode)
    if (dev && dev.location && Number.isFinite(Number(dev.location.x))) {
      edges.push({ x1: Number(dev.location.x), y1: Number(dev.location.y), x2: dest.x, y2: dest.y })
    }
  }
  return edges
})

const deviceBubbles = computed(() => {
  const iconMap = { FLIGHT_DELAY_BOARD: '🛫', SMART_DISPLAY: '📺', BAGGAGE_SCANNER: '🧳', MOBILE_ROBOT: '🤖' }
  return visibleSteps.value.map(s => {
    const dtype = s.deviceType || inferTypeByCap(s.capabilityType)
    return {
      stepSeq: s.stepSeq,
      agentCode: s.deviceAgentCode || 'UNASSIGNED',
      icon: iconMap[dtype] || '📡',
      deviceLabel: s.deviceName || (dtype ? deviceTypeZh(dtype) : '待分派设备'),
      status: s.stepStatus,
      statusText: translateStepStatus(s.stepStatus),
      isActive: Boolean(s.isActive),
      commandText: formatReadableCommand(s.capabilityType, s.inputParams) || capabilityLabel(s.capabilityType),
      feedbackText: formatReadableFeedback(s.outputParams, s.reasonCode)
    }
  })
})

const mapStepBubbles = computed(() => {
  if (mode.value === 'playback') {
    if (playbackPhase.value !== 'BUBBLE') return []
    if (playbackStep.value < 5 || playbackStep.value >= 5 + mergedSteps.value.length) return []
    const activeStep = mergedSteps.value[playbackStep.value - 5]
    if (!activeStep) return []
    return deviceBubbles.value.filter(b => b.stepSeq === activeStep.stepSeq)
  }
  // 实时模式：仅在步骤 EXECUTING 时显示地图气泡，停留约 3 秒后自动隐藏；已完成步骤不再持续显示
  return deviceBubbles.value.filter(b => {
    if (b.status !== 'EXECUTING') return false
    const firstSeen = liveBubbleFirstSeen[b.stepSeq]
    if (!firstSeen) return true
    return (liveNow.value - firstSeen) <= 3200
  })
})

function inferTypeByCap(cap) {
  if (cap === 'CAP_FLIGHT_UPDATE') return 'FLIGHT_DELAY_BOARD'
  if (cap === 'CAP_INFO_DISPLAY') return 'SMART_DISPLAY'
  if (cap === 'CAP_BAGGAGE_MEASURE' || cap === 'CAP_OVERSIZE_ALERT') return 'BAGGAGE_SCANNER'
  return 'MOBILE_ROBOT'
}

function deviceTypeZh(dtype) {
  const map = {
    FLIGHT_DELAY_BOARD: '航班信息屏仿真体',
    SMART_DISPLAY: '智慧显示终端仿真体',
    BAGGAGE_SCANNER: '行李测量仪仿真体',
    MOBILE_ROBOT: '移动服务机器人仿真体'
  }
  return map[dtype] || '智能设备'
}

function poiColor(cat) { return POI_CATEGORIES.find(c => c.key === cat)?.color || '#1677ff' }
function poiCategoryLabel(cat) { return POI_CATEGORIES.find(c => c.key === cat)?.label || cat }

function capabilityLabel(cap) {
  const map = {
    CAP_FLIGHT_UPDATE: '航延屏信息发布',
    CAP_INFO_DISPLAY: '智慧航显引导展示',
    CAP_NOTIFICATION: '现场语音/人员通知',
    CAP_NAVIGATION: '机器人移动引导',
    CAP_ESCORT: '机器人陪同护送',
    CAP_BAGGAGE_MEASURE: '智能行李测量',
    CAP_OVERSIZE_ALERT: '超规行李告警上报'
  }
  return map[cap] || cap || '协同执行步骤'
}

function statusLabel(s) {
  const map = {
    SUBMITTED: '已提交', PLANNING: '待规划', VALIDATING: '校验中',
    EXECUTING: '执行中', COMPLETED: '已完成', FAILED: '已失败',
    PENDING_MANUAL: '待人工处理', MANUAL_TERMINATED: '已人工终止'
  }
  return map[s] || s || '—'
}

function statusColor(s) {
  if (s === 'COMPLETED') return 'green'
  if (s === 'FAILED' || s === 'PENDING_MANUAL') return 'red'
  if (s === 'EXECUTING' || s === 'PLANNING') return 'blue'
  return 'default'
}

function stepTagColor(s) {
  if (s === 'COMPLETED') return 'green'
  if (s === 'SKIPPED' || s === 'FAILED') return 'red'
  if (s === 'DISPATCHED' || s === 'EXECUTING') return 'blue'
  return 'default'
}

function isRunning(s) {
  return ['SUBMITTED', 'PLANNING', 'VALIDATING', 'EXECUTING', 'REPLANNING', 'PENDING_DISPATCH'].includes(s)
}

function stageStatus(idx) {
  if (visibleStageIndex.value > idx) return 'finish'
  if (visibleStageIndex.value === idx) return 'process'
  return 'wait'
}

function filterTaskOption(input, option) {
  const text = String(option?.children?.[0]?.children || '')
  return text.toLowerCase().includes(input.toLowerCase())
}

function handlePickPassenger(pt) {
  if (pt.code) {
    const displayLabel = pt.label && pt.label !== pt.code ? pt.label : resolvePoiDisplayName(pt.code, pois.value)
    manualPassengerPoint.value = { ...pt, label: displayLabel }
    quickForm.origin = pt.code
    quickForm.passengerX = pt.x
    quickForm.passengerY = pt.y
  } else {
    const near = nearestPoi(pt.x, pt.y, pois.value)
    manualPassengerPoint.value = { x: pt.x, y: pt.y, label: near ? `${near.poiName}附近 (${pt.x}, ${pt.y})` : `(${pt.x}, ${pt.y})` }
    quickForm.origin = near ? near.poiCode : ''
    quickForm.passengerX = pt.x
    quickForm.passengerY = pt.y
  }
  pickPassengerMode.value = false
  message.success(`已设置旅客位置：${manualPassengerPoint.value.label}`)
}

function handleQuickOriginChange(code) {
  const poi = pois.value.find(p => p.poiCode === code)
  if (poi) {
    quickForm.passengerX = Math.round(Number(poi.x))
    quickForm.passengerY = Math.round(Number(poi.y))
  }
}

function handlePoiClick(poi) {
  message.info(`${poi.poiName}（${poiCategoryLabel(poi.category)}，坐标 ${Math.round(poi.x)}, ${Math.round(poi.y)}）`)
}

function handleGeomanCreatePoi(pt) {
  openPoiModal({ poiCode: `POI_${Date.now()}`, poiName: '', category: 'GATE', x: pt.x, y: pt.y, zone: '' })
}

async function handleGeomanUpdatePoi(poi) {
  try {
    const res = await updatePoi(poi.id, poi)
    pois.value = res.data || []
    message.success(`已更新 POI「${poi.poiName}」坐标 (${poi.x}, ${poi.y})`)
  } catch (err) {
    message.error(err?.response?.data?.message || '更新 POI 失败')
  }
}

function handleGeomanCreateRegion({ regionType, points }) {
  regionForm.regionType = regionType
  regionForm.regionName = regionType === 'CORRIDOR' ? '新建通行走廊' : '安检后候机隔离区'
  regionForm.points = points
  regionModalOpen.value = true
}

async function handleGeomanUpdateRegion({ id, regionName, regionType, points }) {
  try {
    const res = await updateMapRegion(id, {
      regionName,
      regionType,
      geometryJson: JSON.stringify(points)
    })
    regions.value = res.data || []
    message.success(`已更新区域「${regionName}」几何边界`)
  } catch (err) {
    message.error(err?.response?.data?.message || '更新区域失败')
  }
}

async function handleSaveRegion() {
  if (!regionForm.regionName.trim()) {
    message.warning('请输入区域名称')
    return
  }
  const res = await createMapRegion({
    regionCode: `${regionForm.regionType}_${Date.now()}`,
    regionName: regionForm.regionName.trim(),
    regionType: regionForm.regionType,
    geometryJson: JSON.stringify(regionForm.points)
  })
  regions.value = res.data || []
  regionModalOpen.value = false
  message.success('已保存矢量区域')
}

async function handleDeleteRegion(id) {
  const res = await deleteMapRegion(id)
  regions.value = res.data || []
  message.success('已删除区域')
}

function openPoiModal(record) {
  if (record) {
    Object.assign(poiForm, {
      id: record.id || null,
      poiCode: record.poiCode,
      poiName: record.poiName,
      category: record.category,
      x: Number(record.x),
      y: Number(record.y),
      zone: record.zone || '',
      linkedDeviceCode: record.linkedDeviceCode || null
    })
  } else {
    Object.assign(poiForm, { id: null, poiCode: '', poiName: '', category: 'GATE', x: 600, y: 4200, zone: '', linkedDeviceCode: null })
  }
  poiModalOpen.value = true
}

function handlePoiCategoryChange(val) {
  if (val === 'MEASURE' && scannerDevices.value.length && !poiForm.linkedDeviceCode) {
    poiForm.linkedDeviceCode = scannerDevices.value[0].deviceCode
    handleScannerDeviceSelect(poiForm.linkedDeviceCode)
  }
}

function handleScannerDeviceSelect(code) {
  const dev = scannerDevices.value.find(d => d.deviceCode === code)
  if (dev && dev.location && Number.isFinite(Number(dev.location.x))) {
    poiForm.x = Number(dev.location.x)
    poiForm.y = Number(dev.location.y)
    if (!poiForm.poiName) poiForm.poiName = `${dev.deviceName}测量点`
    if (!poiForm.poiCode) poiForm.poiCode = `测量点_${dev.deviceCode}`
  }
}

async function handleSavePoi() {
  try {
    const res = poiForm.id ? await updatePoi(poiForm.id, { ...poiForm }) : await createPoi({ ...poiForm })
    pois.value = res.data || []
    poiModalOpen.value = false
    message.success('POI 点位已保存')
  } catch (err) {
    message.error(err?.response?.data?.message || '保存 POI 失败')
  }
}

async function handleDeletePoi(id) {
  try {
    const res = await deletePoi(id)
    pois.value = Array.isArray(res.data) ? res.data : []
    if (res.message && res.message !== 'success') {
      message.info(res.message)
    } else {
      message.success('已删除 POI')
    }
  } catch {
    await loadMapLayoutData()
  }
}

async function handleSyncScanners() {
  syncingScanners.value = true
  try {
    const res = await syncScannerPois()
    pois.value = res.data || []
    message.success('已自动同步智能行李测量仿真体实时坐标')
  } finally {
    syncingScanners.value = false
  }
}

function handleExportGeoJson() {
  const geo = mapEditorRef.value?.exportGeoJson()
  if (!geo) return
  const blob = new Blob([JSON.stringify(geo, null, 2)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `f2-terminal-layout-${Date.now()}.geojson`
  a.click()
  URL.revokeObjectURL(url)
  message.success('已导出标准 GeoJSON 矢量文件')
}

function triggerGeoJsonImport() {
  geoJsonInputRef.value?.click()
}

function isValidCoordPair(pair) {
  return Array.isArray(pair) && pair.length >= 2
    && pair[0] !== null && pair[0] !== '' && Number.isFinite(Number(pair[0]))
    && pair[1] !== null && pair[1] !== '' && Number.isFinite(Number(pair[1]))
}

async function handleImportGeoJson(e) {
  const file = e.target?.files?.[0]
  if (!file) return
  try {
    let geo
    try {
      geo = JSON.parse(await file.text())
    } catch {
      message.error('GeoJSON 文件解析失败，请确认文件内容为有效 JSON')
      return
    }
    if (!geo || typeof geo !== 'object' || geo.type !== 'FeatureCollection' || !Array.isArray(geo.features)) {
      message.error('无效的 GeoJSON 文件：需为包含 features 数组的 FeatureCollection')
      return
    }
    if (geo.features.length === 0) {
      message.warning('GeoJSON 文件中未包含任何要素')
      return
    }
    const batchTs = Date.now()
    let successCount = 0
    let failCount = 0
    let skippedCount = 0
    for (let i = 0; i < geo.features.length; i++) {
      const f = geo.features[i]
      if (!f || typeof f !== 'object' || !f.geometry || typeof f.geometry !== 'object') {
        skippedCount++
        continue
      }
      const p = (f.properties && typeof f.properties === 'object') ? f.properties : {}
      const geomType = f.geometry.type
      const coords = f.geometry.coordinates
      if (geomType === 'Point' && isValidCoordPair(coords)) {
        try {
          await createPoi({
            poiCode: p.poiCode || `GEO_POI_${batchTs}_${i}`,
            poiName: p.poiName || p.name || `导入点位 ${i + 1}`,
            category: p.category || 'SERVICE',
            x: Number(coords[0]),
            y: Number(coords[1]),
            zone: p.zone || ''
          }, { silent: true })
          successCount++
        } catch {
          failCount++
        }
      } else if (geomType === 'LineString' && Array.isArray(coords) && coords.length >= 2 && coords.every(isValidCoordPair)) {
        const pts = coords.map(([x, y]) => ({ x: Number(x), y: Number(y) }))
        try {
          await createMapRegion({
            regionCode: p.regionCode || `GEO_CORR_${batchTs}_${i}`,
            regionName: p.regionName || p.name || `导入走廊 ${i + 1}`,
            regionType: 'CORRIDOR',
            geometryJson: JSON.stringify(pts)
          }, { silent: true })
          successCount++
        } catch {
          failCount++
        }
      } else if (geomType === 'Polygon' && Array.isArray(coords?.[0]) && coords[0].length >= 3 && coords[0].every(isValidCoordPair)) {
        const ring = coords[0]
        const first = ring[0]
        const last = ring[ring.length - 1]
        const isClosed = ring.length >= 4 && Number(first[0]) === Number(last[0]) && Number(first[1]) === Number(last[1])
        const pts = (isClosed ? ring.slice(0, -1) : ring).map(([x, y]) => ({ x: Number(x), y: Number(y) }))
        if (pts.length < 3) {
          skippedCount++
          continue
        }
        try {
          await createMapRegion({
            regionCode: p.regionCode || `GEO_ZONE_${batchTs}_${i}`,
            regionName: p.regionName || p.name || `导入区域 ${i + 1}`,
            regionType: p.regionType || 'ISOLATED_ZONE',
            geometryJson: JSON.stringify(pts)
          }, { silent: true })
          successCount++
        } catch {
          failCount++
        }
      } else {
        skippedCount++
      }
    }
    if (successCount > 0) {
      await loadMapLayoutData()
    }
    const detailParts = [`成功 ${successCount} 项`]
    if (failCount > 0) detailParts.push(`失败 ${failCount} 项`)
    if (skippedCount > 0) detailParts.push(`跳过 ${skippedCount} 项`)
    if (successCount > 0 && failCount === 0 && skippedCount === 0) {
      message.success(`成功导入 ${successCount} 项 GeoJSON 要素`)
    } else if (successCount > 0) {
      message.warning(`GeoJSON 导入完成：${detailParts.join('，')}`)
    } else if (failCount > 0) {
      message.error(`GeoJSON 导入失败：${detailParts.join('，')}（请检查编码是否重复或字段是否合法）`)
    } else {
      message.warning(`未导入任何要素：跳过 ${skippedCount} 项不支持或坐标无效的要素`)
    }
  } finally {
    if (e.target) e.target.value = ''
  }
}

async function loadMapLayoutData() {
  try {
    const res = await getMapLayout()
    if (res.data?.pois?.length) pois.value = res.data.pois
    regions.value = res.data?.regions || []
  } catch {}
}

async function loadSnapshot() {
  const res = await request.get('/situation/snapshot')
  if (unmounted) return
  devices.value = res.data?.agents || res.data?.devices || []
}

async function loadTaskDetails(taskId) {
  if (!taskId || unmounted) return
  const [tRes, pRes, cRes, sRes, cmdRes] = await Promise.all([
    getTask(taskId),
    getPlanVersions(taskId),
    getContextSnapshots(taskId),
    getStepAssignments(taskId),
    getTaskBoardCommands(taskId).catch(() => ({ data: [] }))
  ])
  if (unmounted) return
  currentTask.value = tRes.data
  planVersions.value = pRes.data || []
  contextSnapshots.value = cRes.data || []
  stepAssignments.value = sRes.data || []
  taskCommands.value = cmdRes.data || []
}

async function refreshAll() {
  if (unmounted) return
  loading.value = true
  try {
    const [listRes] = await Promise.all([listTasks({ page: 1, size: 30 }), loadSnapshot(), loadMapLayoutData()])
    if (unmounted) return
    taskList.value = listRes.data?.content || []
    if (!selectedTaskId.value) {
      const qId = Number(route.query.taskId)
      selectedTaskId.value = qId || taskList.value[0]?.id || null
    }
    if (selectedTaskId.value) await loadTaskDetails(selectedTaskId.value)
  } finally {
    if (!unmounted) loading.value = false
  }
}

async function handleSelectTask(id) {
  manualPassengerPoint.value = null
  await loadTaskDetails(id)
  if (mode.value === 'playback') resetPlayback()
}

function getPlaybackLegMetrics(activeIdx) {
  const escortIndices = mergedSteps.value
    .map((s, idx) => (s.capabilityType === 'CAP_ESCORT' || s.capabilityType === 'CAP_NAVIGATION' ? idx : -1))
    .filter(idx => idx >= 0)
  const step = mergedSteps.value[activeIdx]
  const isRobotStep = escortIndices.includes(activeIdx)
  const pickupOnly = isPickupNavStep(step, activeIdx)
  const moveIndices = escortIndices.filter(idx => !isPickupNavStep(mergedSteps.value[idx], idx))
  const movePos = moveIndices.indexOf(activeIdx)
  const hasPriorPickup = escortIndices.some(idx => idx < activeIdx && isPickupNavStep(mergedSteps.value[idx], idx))
  let approachLen = 0
  let legLen = 0
  if (isRobotStep) {
    const robotAgentCode = step?.deviceAgentCode || step?.agentCode
    const robotDev = devices.value.find(d => d.agentId === robotAgentCode || d.deviceCode === robotAgentCode)
    if ((pickupOnly || (movePos === 0 && !hasPriorPickup)) && robotDev && passengerBasePoint.value) {
      approachLen = polylineLength(buildApproachPath(robotDev, passengerBasePoint.value))
    }
    if (!pickupOnly && movePos >= 0) {
      const legs = routeLegs.value
      const legPts = legs[Math.min(movePos, Math.max(0, legs.length - 1))] || routeInfo.value?.points || []
      legLen = polylineLength(legPts)
    }
  }
  return { isRobotStep, pickupOnly, movePos, hasPriorPickup, approachLen, legLen }
}

function getReturnPathLength() {
  const firstEscort = mergedSteps.value.find(s => s.capabilityType === 'CAP_ESCORT' || s.capabilityType === 'CAP_NAVIGATION')
  const robotAgentCode = firstEscort?.deviceAgentCode || firstEscort?.agentCode
  const robotDev = devices.value.find(d => d.agentId === robotAgentCode || d.deviceCode === robotAgentCode)
  const fullRoute = routeInfo.value?.points || []
  const approachPts = buildApproachPath(robotDev, passengerBasePoint.value)
  const returnPts = [...[...fullRoute].reverse(), ...[...approachPts].reverse().slice(1)]
  return polylineLength(returnPts)
}

function stopPlaybackLoop() {
  if (playbackRafId !== null) {
    cancelAnimationFrame(playbackRafId)
    playbackRafId = null
  }
  playbackLastTs = 0
  playbackSingleStep = false
}

function resetPlayback() {
  if (mode.value !== 'playback') {
    mode.value = 'playback'
  }
  playbackPlaying.value = false
  stopPlaybackLoop()
  passengerPickedUp.value = false
  playbackStep.value = 0
  playbackPhase.value = 'STAGE'
  playbackPhaseElapsedMs.value = 0
}

function startPlaybackLoop({ singleStep = false } = {}) {
  stopPlaybackLoop()
  playbackSingleStep = singleStep
  playbackPlaying.value = !singleStep
  playbackLastTs = performance.now()

  const advanceAfterStep = () => {
    playbackPhaseElapsedMs.value = 0
    if (playbackStep.value + 1 < 5 + mergedSteps.value.length) {
      playbackStep.value += 1
      playbackPhase.value = 'BUBBLE'
    } else if (hasRobotSteps.value) {
      playbackStep.value = 5 + mergedSteps.value.length
      playbackPhase.value = 'RETURN'
    } else {
      playbackPhase.value = 'DONE'
      playbackPlaying.value = false
      stopPlaybackLoop()
    }
  }

  const tick = (now) => {
    const rawDt = Math.max(0, Math.min(100, now - playbackLastTs))
    playbackLastTs = now
    const dt = rawDt * playbackSpeed.value
    playbackPhaseElapsedMs.value += dt

    // 前序 5 个规划阶段（0..4）：每个阶段固定停留 3 秒
    if (playbackStep.value < 5) {
      if (playbackPhaseElapsedMs.value >= 3000) {
        playbackStep.value += 1
        playbackPhaseElapsedMs.value = 0
        if (playbackStep.value === 5) {
          if (mergedSteps.value.length > 0) {
            playbackPhase.value = 'BUBBLE'
          } else {
            playbackPhase.value = 'DONE'
            playbackPlaying.value = false
            stopPlaybackLoop()
            return
          }
        }
      }
      playbackRafId = requestAnimationFrame(tick)
      return
    }

    // 返程阶段：机器人沿完整规划路径原路返回默认待命点
    if (playbackStep.value >= 5 + mergedSteps.value.length || playbackPhase.value === 'RETURN') {
      const returnLen = getReturnPathLength()
      const duration = Math.max(3000, returnLen * 4.5)
      if (playbackPhaseElapsedMs.value >= duration) {
        playbackPhase.value = 'DONE'
        playbackPhaseElapsedMs.value = 0
        playbackPlaying.value = false
        stopPlaybackLoop()
        return
      }
      playbackRafId = requestAnimationFrame(tick)
      return
    }

    // 执行步骤阶段（5 .. 4 + N）
    const activeIdx = playbackStep.value - 5
    const { isRobotStep, pickupOnly, approachLen, legLen } = getPlaybackLegMetrics(activeIdx)

    if (playbackPhase.value === 'BUBBLE') {
      // 先展示执行气泡并停留 3 秒，随后自动消失并开始移动
      if (playbackPhaseElapsedMs.value >= 3000) {
        playbackPhaseElapsedMs.value = 0
        if (isRobotStep) {
          if (pickupOnly) {
            playbackPhase.value = approachLen > 15 ? 'APPROACH' : 'DWELL'
          } else {
            playbackPhase.value = approachLen > 15 ? 'APPROACH' : 'MOVE'
          }
        } else {
          advanceAfterStep()
          if (playbackRafId === null) return
        }
      }
      playbackRafId = requestAnimationFrame(tick)
      return
    }

    if (playbackPhase.value === 'APPROACH') {
      const duration = Math.max(1800, approachLen * 5)
      if (playbackPhaseElapsedMs.value >= duration) {
        playbackPhaseElapsedMs.value = 0
        if (pickupOnly) {
          playbackPhase.value = 'DWELL'
          if (playbackSingleStep) {
            stopPlaybackLoop()
            return
          }
        } else {
          playbackPhase.value = 'MOVE'
        }
      }
      playbackRafId = requestAnimationFrame(tick)
      return
    }

    if (playbackPhase.value === 'MOVE') {
      const duration = Math.max(3000, legLen * 5.5)
      if (playbackPhaseElapsedMs.value >= duration) {
        playbackPhaseElapsedMs.value = 0
        playbackPhase.value = 'DWELL'
        if (playbackSingleStep) {
          stopPlaybackLoop()
          return
        }
      }
      playbackRafId = requestAnimationFrame(tick)
      return
    }

    if (playbackPhase.value === 'DWELL') {
      if (playbackSingleStep) {
        stopPlaybackLoop()
        return
      }
      // 到达节点后固定会合停留 3 秒，再进入下一步或返程
      if (playbackPhaseElapsedMs.value >= 3000) {
        advanceAfterStep()
        if (playbackRafId === null) return
      }
    }

    playbackRafId = requestAnimationFrame(tick)
  }

  playbackRafId = requestAnimationFrame(tick)
}

function stepForwardPlayback() {
  if (mode.value !== 'playback') {
    mode.value = 'playback'
    playbackStep.value = 0
    playbackPhase.value = 'STAGE'
    playbackPhaseElapsedMs.value = 0
  }
  // 若当前正在单步播放折线动画，再次点击“下一步”直接落位到本步终点
  if (playbackSingleStep && playbackRafId !== null) {
    stopPlaybackLoop()
    playbackPhaseElapsedMs.value = 0
    playbackPhase.value = playbackStep.value >= 5 + mergedSteps.value.length ? 'DONE' : 'DWELL'
    return
  }
  playbackPlaying.value = false
  stopPlaybackLoop()

  if (playbackStep.value < totalPlaybackFrames.value) {
    playbackStep.value += 1
    playbackPhaseElapsedMs.value = 0
    if (playbackStep.value < 5) {
      playbackPhase.value = 'STAGE'
    } else if (playbackStep.value < 5 + mergedSteps.value.length) {
      const activeIdx = playbackStep.value - 5
      const { isRobotStep, pickupOnly, approachLen } = getPlaybackLegMetrics(activeIdx)
      if (isRobotStep) {
        if (pickupOnly) {
          playbackPhase.value = approachLen > 15 ? 'APPROACH' : 'DWELL'
        } else {
          playbackPhase.value = approachLen > 15 ? 'APPROACH' : 'MOVE'
        }
        if (playbackPhase.value === 'APPROACH' || playbackPhase.value === 'MOVE') {
          startPlaybackLoop({ singleStep: true })
        }
      } else {
        playbackPhase.value = 'BUBBLE'
      }
    } else if (hasRobotSteps.value && playbackStep.value === 5 + mergedSteps.value.length) {
      playbackPhase.value = 'RETURN'
      startPlaybackLoop({ singleStep: true })
    } else {
      playbackPhase.value = 'DONE'
    }
  }
}

function togglePlayback() {
  if (mode.value !== 'playback') mode.value = 'playback'
  if (playbackPlaying.value) {
    playbackPlaying.value = false
    stopPlaybackLoop()
    return
  }
  if (playbackStep.value >= totalPlaybackFrames.value || playbackPhase.value === 'DONE') {
    playbackStep.value = 0
    playbackPhase.value = 'STAGE'
    playbackPhaseElapsedMs.value = 0
  }
  startPlaybackLoop({ singleStep: false })
}

async function handleQuickSubmit() {
  quickSubmitting.value = true
  try {
    const originCode = quickForm.origin || `坐标(${quickForm.passengerX}, ${quickForm.passengerY})`
    const originName = quickForm.origin
      ? resolvePoiDisplayName(quickForm.origin, pois.value)
      : `坐标(${quickForm.passengerX}, ${quickForm.passengerY})`
    const viaName = quickForm.viaSecurity ? resolvePoiDisplayName(quickForm.viaSecurity, pois.value) : ''
    const destName = quickForm.destination ? resolvePoiDisplayName(quickForm.destination, pois.value) : ''
    let payload
    if (quickForm.scenario === 'SPECIAL_PASSENGER_SERVICE') {
      const viaText = viaName ? `经${viaName}` : ''
      payload = {
        taskFamily: 'SPECIAL_PASSENGER_SERVICE',
        taskGoal: `请为虚构${quickForm.assistanceType}旅客在${originName}通过智慧航显显示会合提示、通知现场人员，并安排服务机器人前往会合后${viaText}陪同旅客前往${destName}。`,
        sceneParams: {
          assistanceType: quickForm.assistanceType,
          origin: originCode,
          passengerX: quickForm.passengerX,
          passengerY: quickForm.passengerY,
          viaSecurity: quickForm.viaSecurity || null,
          destination: quickForm.destination
        }
      }
    } else if (quickForm.scenario === 'FLIGHT_CHANGE_RESPONSE') {
      const today = new Date().toISOString().slice(0, 10)
      payload = {
        taskFamily: 'FLIGHT_CHANGE_RESPONSE',
        taskGoal: `虚构航班CA1234原计划22:30，延误30分钟至23:00。旅客当前位于${originName}，请先由航延屏发布航班延误信息，然后由智慧航显展示当前位置到${destName}的引导线路图，并安排移动服务机器人陪同旅客前往${destName}。`,
        sceneParams: {
          eventSource: 'MANUAL_FORM',
          flightNumber: 'CA1234',
          changeType: 'DELAY',
          originalTime: `${today}T22:30:00`,
          newTime: `${today}T23:00:00`,
          origin: originCode,
          passengerX: quickForm.passengerX,
          passengerY: quickForm.passengerY,
          newGate: quickForm.destination,
          changeDescription: `虚构航班CA1234延误30分钟，登机口${destName}`
        }
      }
    } else {
      payload = {
        taskFamily: 'OVERSIZE_BAGGAGE_HANDLING',
        taskGoal: `请测量${originName}当前行李的长宽高和重量；超规时上报告警、由智慧航显发布${destName}办理提示，并由移动机器人提供导航；正常行李留存测量结果后结束。`,
        sceneParams: {
          baggageLocation: originCode,
          passengerX: quickForm.passengerX,
          passengerY: quickForm.passengerY,
          targetCounter: quickForm.destination
        }
      }
    }
    const res = await submitTask(payload)
    quickModalOpen.value = false
    mode.value = 'live'
    manualPassengerPoint.value = null
    selectedTaskId.value = res.data.id
    await refreshAll()
    message.success(`已提交协同任务：${res.data.taskCode}`)
  } catch (err) {
    message.error(err?.response?.data?.message || '提交任务失败')
  } finally {
    quickSubmitting.value = false
  }
}

watch(() => currentTask.value?.id, () => {
  for (const k of Object.keys(liveBubbleFirstSeen)) delete liveBubbleFirstSeen[k]
})

watch(mergedSteps, (steps) => {
  const now = Date.now()
  for (const s of steps) {
    if (s.stepStatus === 'EXECUTING' && !liveBubbleFirstSeen[s.stepSeq]) {
      liveBubbleFirstSeen[s.stepSeq] = now
    }
  }
}, { immediate: true })

watch(mode, (val) => {
  if (val === 'live') {
    playbackPlaying.value = false
    stopPlaybackLoop()
    playbackStep.value = 99
    playbackPhase.value = 'DONE'
    playbackPhaseElapsedMs.value = 0
  } else {
    resetPlayback()
  }
})

let unmounted = false

function isAuthRejected(err) {
  const status = err?.response?.status
  return status === 401 || status === 403
}

function stopLivePoll() {
  if (liveTimer) {
    clearTimeout(liveTimer)
    liveTimer = null
  }
}

function scheduleLivePoll() {
  if (unmounted) return
  stopLivePoll()
  const delay = (mode.value === 'live' && isRunning(currentTask.value?.status)) ? 350 : 2000
  liveTimer = setTimeout(async () => {
    liveTimer = null
    if (unmounted) return
    liveNow.value = Date.now()
    if (mode.value === 'live' && selectedTaskId.value) {
      try {
        await Promise.all([loadSnapshot(), loadTaskDetails(selectedTaskId.value)])
      } catch (err) {
        if (isAuthRejected(err)) {
          stopLivePoll()
          return
        }
      }
      if (unmounted) return
    }
    scheduleLivePoll()
  }, delay)
}

onMounted(async () => {
  unmounted = false
  try {
    await refreshAll()
  } catch (err) {
    if (isAuthRejected(err)) return
  }
  if (unmounted) return
  scheduleLivePoll()
})

onBeforeUnmount(() => {
  unmounted = true
  stopLivePoll()
  stopPlaybackLoop()
})
</script>

<style scoped>
.board-header { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 12px; margin-bottom: 12px; }
.board-header h2 { margin: 0; }
.board-header p { margin: 2px 0 0; color: #666; font-size: 13px; }
.map-toolbar { margin-bottom: 8px; }
.route-badge { background: #e6f4ff; color: #0958d9; padding: 2px 8px; border-radius: 4px; font-size: 12px; }
.map-footer { display: flex; justify-content: space-between; font-size: 12px; color: #888; margin-top: 6px; }
.stage-desc { font-size: 12px; color: #444; }
.step-pill { display: flex; align-items: center; gap: 6px; margin-top: 4px; flex-wrap: wrap; }
.bubble-list { display: flex; flex-direction: column; gap: 10px; max-height: 260px; overflow-y: auto; }
.bubble-item { display: flex; gap: 10px; align-items: flex-start; background: #fafafa; border: 1px solid #f0f0f0; border-radius: 8px; padding: 8px 10px; }
.bubble-avatar { font-size: 24px; line-height: 1; background: #fff; border: 1px solid #e8e8e8; border-radius: 50%; width: 38px; height: 38px; display: flex; align-items: center; justify-content: center; flex-shrink: 0; }
.bubble-content { flex: 1; font-size: 12px; }
.bubble-header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 4px; }
.bubble-text { color: #333; word-break: break-word; }
</style>
