<template>
  <div v-if="record" class="model-call-detail" data-testid="model-call-detail">
    <a-descriptions bordered :column="2" size="small" style="margin-bottom: 12px">
      <a-descriptions-item label="调用类型">
        <a-tag :color="callTypeColor(record.callType)">{{ callTypeLabel(record.callType) }}</a-tag>
      </a-descriptions-item>
      <a-descriptions-item label="调用状态">
        <a-tag :color="record.status === 'SUCCESS' ? 'green' : 'red'">
          {{ record.status === 'SUCCESS' ? '成功' : '失败' }}
        </a-tag>
        <span v-if="record.resultCode" style="margin-left: 6px; color: #8c8c8c">结果码：{{ record.resultCode }}</span>
      </a-descriptions-item>
      <a-descriptions-item label="命中通道 / 模型">
        <a-tag :color="providerColor(record.provider)">{{ providerLabel(record.provider) }}</a-tag>
        <span>{{ record.modelName || '—' }}</span>
      </a-descriptions-item>
      <a-descriptions-item label="耗时 / Token">
        <span>{{ record.elapsedMs != null ? `${record.elapsedMs} ms` : '—' }}</span>
        <span v-if="hasTokens" style="margin-left: 10px; color: #595959">
          输入 {{ record.inputTokens ?? 0 }} / 输出 {{ record.outputTokens ?? 0 }} / 合计 {{ record.totalTokens ?? ((record.inputTokens || 0) + (record.outputTokens || 0)) }}
        </span>
      </a-descriptions-item>
      <a-descriptions-item label="任务编号">
        <router-link v-if="record.taskId && record.taskCode" :to="`/tasks/${record.taskId}`">{{ record.taskCode }}</router-link>
        <span v-else>{{ record.taskCode || (record.taskId ? `#${record.taskId}` : '—') }}</span>
      </a-descriptions-item>
      <a-descriptions-item label="调用时间">{{ formatTime(record.createdAt) }}</a-descriptions-item>
      <a-descriptions-item label="Request ID" :span="2">
        <code>{{ record.requestId || '—' }}</code>
      </a-descriptions-item>
      <a-descriptions-item v-if="record.errorMessage" label="错误信息" :span="2">
        <span style="color: #cf1322">{{ record.errorMessage }}</span>
      </a-descriptions-item>
      <a-descriptions-item v-if="record.planRationale" label="规划理由（planRationale）" :span="2">
        <div style="white-space: pre-wrap">{{ record.planRationale }}</div>
      </a-descriptions-item>
    </a-descriptions>

    <a-tabs v-model:activeKey="activeTab" size="small">
      <a-tab-pane key="request" tab="完整输入（Request JSON）">
        <div class="code-toolbar">
          <a-button size="small" @click="copyText(formattedRequest, '完整输入')">复制输入 JSON</a-button>
        </div>
        <pre class="json-block">{{ formattedRequest || '（无记录）' }}</pre>
      </a-tab-pane>
      <a-tab-pane key="rawResponse" tab="原始响应（Raw Response）">
        <div class="code-toolbar">
          <a-button size="small" @click="copyText(formattedRawResponse, '原始响应')">复制原始响应</a-button>
        </div>
        <pre class="json-block">{{ formattedRawResponse || '（无记录）' }}</pre>
      </a-tab-pane>
      <a-tab-pane v-if="record.parsedResponse" key="parsedResponse" tab="解析后响应（Parsed）">
        <div class="code-toolbar">
          <a-button size="small" @click="copyText(formattedParsedResponse, '解析后响应')">复制解析响应</a-button>
        </div>
        <pre class="json-block">{{ formattedParsedResponse }}</pre>
      </a-tab-pane>
      <a-tab-pane v-if="record.systemPrompt" key="systemPrompt" tab="系统提示词（System Prompt）">
        <div class="code-toolbar">
          <a-button size="small" @click="copyText(record.systemPrompt, '系统提示词')">复制提示词</a-button>
        </div>
        <pre class="json-block">{{ record.systemPrompt }}</pre>
      </a-tab-pane>
    </a-tabs>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'

const props = defineProps({
  record: { type: Object, default: null }
})

const activeTab = ref('request')

watch(() => props.record?.id, () => {
  activeTab.value = 'request'
})

const hasTokens = computed(() =>
  props.record?.inputTokens != null || props.record?.outputTokens != null || props.record?.totalTokens != null
)

function prettyJson(raw) {
  if (!raw) return ''
  if (typeof raw !== 'string') {
    try { return JSON.stringify(raw, null, 2) } catch { return String(raw) }
  }
  const trimmed = raw.trim()
  if ((trimmed.startsWith('{') && trimmed.endsWith('}')) || (trimmed.startsWith('[') && trimmed.endsWith(']'))) {
    try {
      return JSON.stringify(JSON.parse(trimmed), null, 2)
    } catch {
      return raw
    }
  }
  return raw
}

const formattedRequest = computed(() => prettyJson(props.record?.requestPayload))
const formattedRawResponse = computed(() => prettyJson(props.record?.rawResponse))
const formattedParsedResponse = computed(() => prettyJson(props.record?.parsedResponse))

function callTypeLabel(type) {
  if (type === 'GOAL_UNDERSTANDING') return '目标理解'
  if (type === 'PLAN_GENERATION') return '计划生成'
  if (type === 'REPLANNING') return '局部重规划'
  return type || '未知'
}

function callTypeColor(type) {
  if (type === 'GOAL_UNDERSTANDING') return 'blue'
  if (type === 'PLAN_GENERATION') return 'geekblue'
  if (type === 'REPLANNING') return 'orange'
  return 'default'
}

function providerLabel(provider) {
  if (!provider) return '—'
  if (provider.startsWith('PRIORITY_')) return `第${provider.slice('PRIORITY_'.length)}顺位`
  if (provider === 'PRIMARY') return '第一模型'
  if (provider === 'SECONDARY') return '第二模型'
  if (provider === 'EXTERNAL') return '外部端点'
  return provider
}

function providerColor(provider) {
  if (provider === 'PRIORITY_1' || provider === 'PRIMARY') return 'cyan'
  if (provider && provider.startsWith('PRIORITY_')) return 'blue'
  if (provider === 'SECONDARY') return 'purple'
  return 'default'
}

function formatTime(val) {
  if (!val) return '—'
  return String(val).replace('T', ' ').slice(0, 19)
}

async function copyText(text, label) {
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    message.success(`已复制${label}`)
  } catch {
    message.warning('当前浏览器环境不支持自动复制，请手动选择文本复制')
  }
}
</script>

<style scoped>
.code-toolbar {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 6px;
}
.json-block {
  margin: 0;
  padding: 10px 12px;
  background: #fafafa;
  border: 1px solid #f0f0f0;
  border-radius: 4px;
  max-height: 360px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12px;
  line-height: 1.5;
}
</style>
