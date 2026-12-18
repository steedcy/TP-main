<template>
  <div>
    <a-alert
      message="确定性高风险规则由配置管理员维护并版本化（对应TBD-03拍板结论与5.4.5业务规则5）。新增、修改规则内容、启用历史版本或删除规则会更新规则集版本；启用/停用规则不递增版本号。展开规则行可查看历史版本并重新启用实现回滚。"
      type="info"
      style="margin-bottom: 16px"
    />

    <div style="margin-bottom: 16px; display: flex; justify-content: space-between; align-items: center">
      <a-button type="primary" @click="openCreateModal" data-testid="btn-create-risk-rule">
        新增规则
      </a-button>
      <span style="color: #666">
        当前规则集版本：<strong data-testid="risk-rule-set-version">{{ currentRuleSetVersion }}</strong>
      </span>
    </div>

    <a-table
      :dataSource="rules"
      :columns="columns"
      rowKey="ruleCode"
      v-model:expandedRowKeys="expandedRowKeys"
      @expand="handleExpand"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'ruleCode'">
          <span>{{ record.ruleCode }}</span>
          <a-tag v-if="isPresetRule(record)" color="blue" style="margin-left: 8px">预置</a-tag>
        </template>
        <template v-else-if="column.key === 'enabled'">
          <a-switch
            v-model:checked="record.enabled"
            :loading="record._updating"
            @change="(val) => toggleEnabled(record, val)"
          />
        </template>
        <template v-else-if="column.key === 'action'">
          <a-space>
            <a-button size="small" @click="openEditModal(record)">编辑规则内容</a-button>
            <a-tooltip v-if="isPresetRule(record)" title="预置风险规则不可删除">
              <a-button size="small" danger disabled>删除</a-button>
            </a-tooltip>
            <a-tooltip v-else-if="record.enabled" title="请先停用后再删除">
              <a-button size="small" danger disabled>删除</a-button>
            </a-tooltip>
            <a-popconfirm
              v-else
              title="确认删除该规则？删除后页面不再展示，历史版本与审计记录仍将保留。"
              @confirm="handleDelete(record)"
            >
              <a-button size="small" danger :loading="record._deleting">删除</a-button>
            </a-popconfirm>
          </a-space>
        </template>
      </template>

      <template #expandedRowRender="{ record }">
        <div style="padding: 4px 12px">
          <div style="font-weight: 500; margin-bottom: 8px; color: #555">历史版本记录</div>
          <a-table
            :dataSource="versionsMap[record.ruleCode] || []"
            :columns="versionColumns"
            :loading="!!versionsLoading[record.ruleCode]"
            :pagination="false"
            size="small"
            rowKey="id"
          >
            <template #bodyCell="{ column, record: ver }">
              <template v-if="column.key === 'changeType'">
                <a-tag>{{ changeTypeLabel(ver.changeType) }}</a-tag>
              </template>
              <template v-else-if="column.key === 'createdAt'">
                {{ formatDateTime(ver.createdAt) }}
              </template>
              <template v-else-if="column.key === 'status'">
                <a-tag v-if="isCurrentActiveVersion(record, ver)" color="green">当前生效</a-tag>
                <a-tag v-else-if="ver.ruleVersion === record.ruleVersion" color="default">当前版本（已停用）</a-tag>
                <a-tag v-else color="default">历史版本</a-tag>
              </template>
              <template v-else-if="column.key === 'versionAction'">
                <span v-if="isCurrentActiveVersion(record, ver)" style="color: #999">—</span>
                <a-popconfirm
                  v-else
                  :title="`确认启用版本 ${ver.ruleVersion}？将恢复该版本规则内容并设为启用状态。`"
                  @confirm="handleEnableVersion(record, ver)"
                >
                  <a-button size="small" type="link" :loading="enablingVersionId === ver.id">启用此版本</a-button>
                </a-popconfirm>
              </template>
            </template>
          </a-table>
        </div>
      </template>
    </a-table>

    <!-- DEF-S3-042：新增规则表单模态框 -->
    <a-modal
      v-model:open="createVisible"
      title="新增确定性高风险规则"
      :confirmLoading="createLoading"
      @ok="handleCreate"
      @cancel="closeCreateModal"
    >
      <a-form :model="createForm" layout="vertical">
        <a-form-item label="规则编号" required extra="仅允许字母、数字、下划线及连字符，长度不超过64个字符">
          <a-input
            v-model:value="createForm.ruleCode"
            placeholder="例如：RULE_CUSTOM_CHECK"
            maxlength="64"
            data-testid="input-rule-code"
          />
        </a-form-item>
        <a-form-item label="规则内容" required extra="详细描述规则判定条件与边界，不超过1000个字符">
          <a-textarea
            v-model:value="createForm.ruleContent"
            placeholder="请输入规则内容与命中条件描述..."
            :rows="4"
            maxlength="1000"
            data-testid="input-rule-content"
          />
        </a-form-item>
        <a-form-item label="默认启用">
          <a-switch v-model:checked="createForm.enabled" data-testid="switch-rule-enabled" />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 编辑规则内容模态框 -->
    <a-modal
      v-model:open="editVisible"
      :title="`编辑规则内容 - ${editingRule?.ruleCode}`"
      :confirmLoading="editLoading"
      @ok="handleEdit"
      @cancel="editVisible = false"
    >
      <a-form layout="vertical">
        <a-form-item label="当前版本">
          <span>{{ editingRule?.ruleVersion }}</span>
        </a-form-item>
        <a-form-item label="规则内容" required extra="修改内容将使规则版本递增并更新规则集版本">
          <a-textarea
            v-model:value="editContent"
            placeholder="请输入规则内容..."
            :rows="4"
            maxlength="1000"
          />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import request from '../../api/request'
import { formatDateTime } from '../../utils/dateTime'

const SEEDED_RULE_CODES = new Set([
  'RULE_ESCORT_SPECIAL_PASSENGER',
  'RULE_CROSS_ZONE',
  'RULE_RESOURCE_CRITICAL'
])

const rules = ref([])
const currentRuleSetVersion = ref('V1.0')
const expandedRowKeys = ref([])
const versionsMap = reactive({})
const versionsLoading = reactive({})
const enablingVersionId = ref(null)

const columns = [
  { title: '规则编号', dataIndex: 'ruleCode', key: 'ruleCode', width: 280 },
  { title: '规则内容', dataIndex: 'ruleContent', key: 'ruleContent' },
  { title: '版本号', dataIndex: 'ruleVersion', key: 'ruleVersion', width: 100 },
  { title: '启用', key: 'enabled', width: 90 },
  { title: '操作', key: 'action', width: 210 }
]

const versionColumns = [
  { title: '版本号', dataIndex: 'ruleVersion', key: 'ruleVersion', width: 90 },
  { title: '规则内容', dataIndex: 'ruleContent', key: 'ruleContent' },
  { title: '变更类型', key: 'changeType', width: 100 },
  { title: '操作人', dataIndex: 'operator', key: 'operator', width: 110 },
  { title: '记录时间', key: 'createdAt', width: 170 },
  { title: '状态', key: 'status', width: 130 },
  { title: '操作', key: 'versionAction', width: 110 }
]

function isPresetRule(record) {
  return Boolean(record?.preset || SEEDED_RULE_CODES.has(record?.ruleCode))
}

function isCurrentActiveVersion(rule, ver) {
  return Boolean(rule?.enabled) && ver?.ruleVersion === rule?.ruleVersion && ver?.ruleContent === rule?.ruleContent
}

function changeTypeLabel(type) {
  return { INIT: '初始', CREATE: '新增', UPDATE: '编辑', ROLLBACK: '回滚' }[type] || type || '—'
}

async function fetchList() {
  try {
    const [listResp, verResp] = await Promise.all([
      request.get('/risk-rules'),
      request.get('/risk-rules/version')
    ])
    rules.value = listResp.data || []
    currentRuleSetVersion.value = verResp.data?.ruleSetVersion || 'V1.0'
  } catch (err) {
    message.error(err.message || '获取规则列表失败')
  }
}

async function loadVersions(ruleCode) {
  versionsLoading[ruleCode] = true
  try {
    const resp = await request.get(`/risk-rules/${ruleCode}/versions`)
    versionsMap[ruleCode] = resp.data || []
  } catch (err) {
    message.error(err.message || '获取历史版本失败')
  } finally {
    versionsLoading[ruleCode] = false
  }
}

function handleExpand(expanded, record) {
  if (expanded && record?.ruleCode) {
    loadVersions(record.ruleCode)
  }
}

async function toggleEnabled(record, enabled) {
  record._updating = true
  try {
    const resp = await request.post(`/risk-rules/${record.ruleCode}/update`, { enabled })
    if (resp.data) {
      record.ruleVersion = resp.data.ruleVersion
      record.enabled = resp.data.enabled
    }
    message.success(`规则 ${record.ruleCode} 已${enabled ? '启用' : '停用'}`)
    await fetchList()
  } catch (err) {
    record.enabled = !enabled
    message.error(err.message || '更新规则状态失败')
  } finally {
    record._updating = false
  }
}

async function handleDelete(record) {
  record._deleting = true
  try {
    await request.delete(`/risk-rules/${record.ruleCode}`)
    message.success(`规则 ${record.ruleCode} 已删除`)
    expandedRowKeys.value = expandedRowKeys.value.filter((k) => k !== record.ruleCode)
    delete versionsMap[record.ruleCode]
    await fetchList()
  } catch (err) {
    message.error(err.message || '删除规则失败')
  } finally {
    record._deleting = false
  }
}

async function handleEnableVersion(record, ver) {
  enablingVersionId.value = ver.id
  try {
    await request.post(`/risk-rules/${record.ruleCode}/versions/${ver.id}/enable`)
    message.success(`已启用规则 ${record.ruleCode} 的 ${ver.ruleVersion} 版本`)
    await fetchList()
    if (expandedRowKeys.value.includes(record.ruleCode)) {
      await loadVersions(record.ruleCode)
    }
  } catch (err) {
    message.error(err.message || '启用历史版本失败')
  } finally {
    enablingVersionId.value = null
  }
}

// 新增规则模态框
const createVisible = ref(false)
const createLoading = ref(false)
const createForm = reactive({
  ruleCode: '',
  ruleContent: '',
  enabled: true
})

function openCreateModal() {
  createForm.ruleCode = ''
  createForm.ruleContent = ''
  createForm.enabled = true
  createVisible.value = true
}

function closeCreateModal() {
  createVisible.value = false
}

async function handleCreate() {
  const code = (createForm.ruleCode || '').trim()
  const content = (createForm.ruleContent || '').trim()
  if (!code) {
    message.warning('请输入规则编号')
    return
  }
  if (!content) {
    message.warning('请输入规则内容')
    return
  }
  createLoading.value = true
  try {
    await request.post('/risk-rules', {
      ruleCode: code,
      ruleContent: content,
      enabled: createForm.enabled
    })
    message.success('新规则创建成功，规则集版本已更新')
    createVisible.value = false
    await fetchList()
  } catch (err) {
    message.error(err.message || '创建规则失败')
  } finally {
    createLoading.value = false
  }
}

// 编辑规则模态框
const editVisible = ref(false)
const editLoading = ref(false)
const editingRule = ref(null)
const editContent = ref('')

function openEditModal(record) {
  editingRule.value = record
  editContent.value = record.ruleContent || ''
  editVisible.value = true
}

async function handleEdit() {
  if (!editingRule.value) return
  const ruleCode = editingRule.value.ruleCode
  const content = (editContent.value || '').trim()
  if (!content) {
    message.warning('规则内容不能为空')
    return
  }
  editLoading.value = true
  try {
    const prevVersion = editingRule.value.ruleVersion
    const resp = await request.post(`/risk-rules/${ruleCode}/update`, {
      ruleContent: content
    })
    const newVersion = resp.data?.ruleVersion
    if (newVersion && newVersion !== prevVersion) {
      message.success(`规则已更新，版本号已递增至 ${newVersion}`)
    } else {
      message.info('规则内容未变化')
    }
    editVisible.value = false
    await fetchList()
    if (expandedRowKeys.value.includes(ruleCode)) {
      await loadVersions(ruleCode)
    }
  } catch (err) {
    message.error(err.message || '修改规则内容失败')
  } finally {
    editLoading.value = false
  }
}

onMounted(fetchList)
</script>
