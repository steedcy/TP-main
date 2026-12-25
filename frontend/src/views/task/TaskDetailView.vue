<template>
  <div v-if="task">
    <a-descriptions bordered :column="2">
      <a-descriptions-item label="任务编号">{{ task.taskCode }}</a-descriptions-item>
      <a-descriptions-item label="状态"><a-tag>{{ statusLabel(task.status) }}</a-tag></a-descriptions-item>
      <a-descriptions-item label="任务目标" :span="2">{{ task.taskGoal }}</a-descriptions-item>
      <a-descriptions-item label="任务族">{{ taskFamilyLabel(task.taskFamily) }}</a-descriptions-item>
      <a-descriptions-item label="重规划次数">{{ task.replanUsed ? '1 / 1' : '0 / 1' }}</a-descriptions-item>
      <a-descriptions-item :label="task.status === 'COMPLETED' ? '历史失败/降级原因' : '失败/降级原因'" v-if="task.failureReason || task.downgradeReason" :span="2">
        {{ replaceCapabilityCodesInText(task.failureReason || task.downgradeReason) }}
      </a-descriptions-item>
    </a-descriptions>

    <!-- 对应5.4.1界面元素：解析结果、待补充问题 -->
    <a-card title="目标理解结果" style="margin-top: 16px" v-if="task.goalParsingResult || task.missingInfoQuestions?.length">
      <a-descriptions bordered :column="1" v-if="task.goalParsingResult">
        <a-descriptions-item label="起点">{{ poiLabel(task.goalParsingResult.origin) }}</a-descriptions-item>
        <a-descriptions-item label="目的地">{{ poiLabel(task.goalParsingResult.destination) }}</a-descriptions-item>
        <a-descriptions-item label="约束条件">{{ (task.goalParsingResult.constraints || []).join('；') || '—' }}</a-descriptions-item>
        <a-descriptions-item label="完成条件">{{ task.goalParsingResult.completionCondition || '—' }}</a-descriptions-item>
      </a-descriptions>
      <a-alert v-if="task.missingInfoQuestions?.length" type="warning" show-icon style="margin-top: 8px"
               message="待补充问题" :description="task.missingInfoQuestions.join('；')" />
      <a-form v-if="isOperator && ['PLANNING', 'PENDING_MANUAL'].includes(task.status) && task.missingInfoQuestions?.length"
              layout="vertical" style="margin-top: 12px" @finish="handleClarify">
        <a-form-item v-for="question in task.missingInfoQuestions" :key="question" :label="question" required>
          <a-input v-model:value="clarificationAnswers[question]" :maxlength="500" />
        </a-form-item>
        <a-button type="primary" html-type="submit" :loading="clarifying">提交补充信息</a-button>
      </a-form>
    </a-card>

    <!-- 对应5.4.2规划上下文构建：参与规划的代理清单、能力覆盖情况、快照生成时间 -->
    <a-card title="规划依据（上下文快照）" style="margin-top: 16px" v-if="contextSnapshots.length">
      <a-collapse>
        <a-collapse-panel v-for="snap in contextSnapshots" :key="snap.id"
                           :header="`${snap.snapshotCode} - 生成时间: ${formatDateTime(snap.generatedAt)}`">
          <p><b>能力覆盖：</b>{{ formatCapabilityCoverage(snap.capabilityCoverage) }}</p>
          <p><b>参与规划的代理（{{ formatSnapshotAgents(snap.agents).length }}）：</b></p>
          <a-table v-if="formatSnapshotAgents(snap.agents).length"
                   :dataSource="formatSnapshotAgents(snap.agents)"
                   :columns="snapshotAgentColumns"
                   :pagination="false"
                   size="small"
                   rowKey="agentId"
                   bordered
                   style="margin-bottom: 10px" />
          <a-empty v-else description="暂无参与规划的代理" style="margin: 8px 0" />
          <p data-testid="snapshot-failed-agents">
            <b>查询失败的代理：</b>
            <span v-if="formatFailedAgentCodes(snap.failedAgentCodes).length" style="color: #cf1322">
              {{ formatFailedAgentCodes(snap.failedAgentCodes).join('，') }}
            </span>
            <span v-else style="color: #8c8c8c">无</span>
          </p>
        </a-collapse-panel>
      </a-collapse>
    </a-card>

    <!-- 对应5.4.3~5.4.6：候选步骤、三类校验结果与错误清单、监督判定、降级信息 -->
    <a-card title="计划版本与校验/判定结果" style="margin-top: 16px" v-if="planVersions.length">
      <a-tabs v-model:activeKey="activePlanTab">
        <a-tab-pane v-for="pv in planVersions" :key="pv.versionNo"
                    :tab="`版本${pv.versionNo}（${sourceLabel(pv.source)}）`">
          <a-descriptions bordered :column="2" size="small">
            <a-descriptions-item label="结构校验">{{ checkLabel(pv.structureCheckResult) }}</a-descriptions-item>
            <a-descriptions-item label="能力校验">{{ checkLabel(pv.capabilityCheckResult) }}</a-descriptions-item>
            <a-descriptions-item label="约束校验">{{ checkLabel(pv.constraintCheckResult) }}</a-descriptions-item>
            <a-descriptions-item label="冻结时间">{{ formatDateTime(pv.frozenAt, '未冻结') }}</a-descriptions-item>
            <a-descriptions-item label="风险等级" v-if="pv.riskLevel">{{ pv.riskLevel }}</a-descriptions-item>
            <a-descriptions-item label="推荐处置" v-if="pv.riskLevel">{{ recommendedActionText(pv) }}</a-descriptions-item>
            <a-descriptions-item label="风险原因" v-if="pv.riskReasonCode">{{ pv.riskReasonCode }}</a-descriptions-item>
            <a-descriptions-item label="判定依据" :span="2" v-if="pv.judgmentBasis">{{ replaceCapabilityCodesInText(pv.judgmentBasis) }}</a-descriptions-item>
            <a-descriptions-item label="置信度" v-if="pv.confidence != null">{{ pv.confidence }}</a-descriptions-item>
            <a-descriptions-item label="规则集版本" v-if="pv.ruleSetVersion">{{ pv.ruleSetVersion }}</a-descriptions-item>
          </a-descriptions>

          <a-alert v-if="pv.validationErrors?.length" type="error" show-icon style="margin: 8px 0"
                    message="校验错误清单">
            <template #description>
              <ul>
                <li v-for="(err, i) in pv.validationErrors" :key="i">
                  [{{ formatValidationErrorType(err.errorType) }}] 步骤{{ err.stepSeq ?? '—' }}：{{ replaceCapabilityCodesInText(err.description) }}（{{ formatValidationReasonCode(err.reasonCode) }}）
                </li>
              </ul>
            </template>
          </a-alert>

          <!-- 基线降级：原计划与所用模板的关联入口，以及目标/能力/五步限制的逐项匹配依据（DEF-S3-067） -->
          <template v-if="pv.source === 'BASELINE_TEMPLATE'">
            <a-descriptions bordered :column="2" size="small" style="margin-top: 8px" data-testid="baseline-template-ref">
              <a-descriptions-item label="计划来源">
                <a-tag color="blue">固定来源基线模板</a-tag>
              </a-descriptions-item>
              <a-descriptions-item label="原计划版本" v-if="priorPlanVersion(pv)">
                <a @click="activePlanTab = priorPlanVersion(pv).versionNo" data-testid="prior-plan-link">
                  版本{{ priorPlanVersion(pv).versionNo }}（{{ sourceLabel(priorPlanVersion(pv).source) }}）
                </a>
              </a-descriptions-item>
              <a-descriptions-item label="所用基线模板">
                <router-link v-if="pv.baselineTemplateId" to="/baseline-templates">
                  {{ templateRefOf(pv)?.name || ('模板#' + pv.baselineTemplateId) }}
                </router-link>
                <a-button
                  v-if="pv.baselineTemplateId"
                  type="link"
                  size="small"
                  style="margin-left: 8px"
                  @click="openBaselineTemplateModal(pv.baselineTemplateId)"
                  data-testid="view-baseline-template-btn"
                >
                  查看详情
                </a-button>
                <span v-else>—</span>
              </a-descriptions-item>
              <a-descriptions-item label="模板版本（冻结时）">
                <router-link v-if="pv.baselineTemplateId" to="/baseline-templates">
                  {{ templateRefOf(pv)?.version || '—' }}
                </router-link>
                <a-button
                  v-if="pv.baselineTemplateId"
                  type="link"
                  size="small"
                  style="margin-left: 8px"
                  @click="openBaselineTemplateModal(pv.baselineTemplateId)"
                  data-testid="view-frozen-template-btn"
                >
                  查看详情
                </a-button>
                <span v-else>{{ templateRefOf(pv)?.version || '—' }}</span>
                <span v-if="templateRefOf(pv)?.currentVersion && templateRefOf(pv).currentVersion !== templateRefOf(pv).version"
                      style="color: #999">（模板当前为 {{ templateRefOf(pv).currentVersion }}）</span>
              </a-descriptions-item>
              <a-descriptions-item label="降级原因" :span="2" v-if="task.downgradeReason">{{ replaceCapabilityCodesInText(task.downgradeReason) }}</a-descriptions-item>
            </a-descriptions>
            <a-table :dataSource="matchRowsOf(pv)" size="small" :pagination="false" rowKey="item" style="margin-top: 8px"
                     :columns="[{ title: '匹配项', dataIndex: 'item' }, { title: '任务要求', dataIndex: 'expected' },
                                { title: '模板/计划', dataIndex: 'actual' }, { title: '结果', dataIndex: 'ok',
                                  customRender: ({ text }) => text ? '匹配' : '不匹配' }]" />
          </template>

          <!-- DEF-S3-036：候选计划摘要（步骤数、剩余额度、规划说明） -->
          <a-descriptions bordered :column="2" size="small" style="margin-top: 8px" data-testid="candidate-plan-summary">
            <a-descriptions-item label="可执行步骤数">{{ executableStepCount(pv) }} / 5</a-descriptions-item>
            <a-descriptions-item label="剩余步骤额度">{{ Math.max(0, 5 - executableStepCount(pv)) }}</a-descriptions-item>
            <a-descriptions-item label="规划说明" :span="2">{{ planNote(pv) }}</a-descriptions-item>
          </a-descriptions>
          <p style="margin-top: 8px"><b>候选步骤：</b></p>
          <a-table :dataSource="pv.planSteps" :columns="stepColumns" rowKey="stepSeq" size="small" :pagination="false" :scroll="{ x: 1120 }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.dataIndex === 'capabilityType'">{{ capabilityLabel(record.capabilityType) }}</template>
              <template v-else-if="column.dataIndex === 'inputParams'">
                <div v-if="stepInputParamEntries(record).length" style="line-height: 1.6; word-break: break-word; overflow-wrap: anywhere; white-space: pre-wrap">
                  <div v-for="(item, idx) in stepInputParamEntries(record)" :key="idx">
                    <span style="color: #595959">{{ item.label }}：</span><span>{{ item.value }}</span>
                  </div>
                </div>
                <span v-else>—</span>
              </template>
              <template v-else-if="column.key === 'paramSource'">{{ paramSourceOf(pv, record) }}</template>
              <template v-else-if="column.key === 'candidates'">{{ candidatesOf(pv, record) }}</template>
            </template>
          </a-table>
        </a-tab-pane>
      </a-tabs>
    </a-card>

    <!-- 对应5.5.1步骤设备匹配与任务接受、5.5.2业务指令下发与执行反馈 -->
    <a-card title="步骤设备分配与执行情况" id="step-assignments" style="margin-top: 16px" v-if="stepAssignments.length">
      <div style="margin-bottom: 12px" data-testid="task-progress">
        <b>执行进度：</b>{{ progressLabel }}
        <a-progress :percent="progress.percent" size="small" style="max-width: 360px"
                    :status="progress.failed ? 'exception' : (progress.percent === 100 ? 'success' : 'active')" />
      </div>
      <a-table :dataSource="stepAssignments" :columns="stepAssignmentColumns" rowKey="id" size="small" :pagination="false" :rowClassName="stepAssignmentRowClassName">
        <template #bodyCell="{ column, record }">
          <template v-if="column.dataIndex === 'stepSeq'">
            <span :id="`step-${record.stepSeq}`" class="step-seq-cell" :class="{ 'step-seq-highlighted': isHighlightedStep(record) }">
              <span>{{ record.stepSeq }}</span>
              <a-tag v-if="isHighlightedStep(record)" color="red" style="margin-inline-end: 0">异常定位</a-tag>
            </span>
          </template>
          <template v-else-if="column.dataIndex === 'deviceAgentCode'">
            <span>{{ resolveDeviceName(record.deviceAgentCode) || '未分配' }}</span>
          </template>
          <template v-else-if="column.dataIndex === 'stepStatus'">
            <a-tag :color="stepStatusColor(record.stepStatus)">{{ stepStatusLabel(record.stepStatus) }}</a-tag>
            <span v-if="record.reasonCode === 'MEASUREMENT_EVENT_REUSED'">采用已登记的测量事件</span>
          </template>
          <template v-else-if="column.dataIndex === 'acceptanceResponseTime'">
            <span>{{ formatAcceptanceTime(record) }}</span>
          </template>
        </template>
      </a-table>
    </a-card>

    <a-card v-if="task.taskFamily === 'FLIGHT_CHANGE_RESPONSE'" title="航班变更渠道响应" style="margin-top: 16px">
      <a-descriptions bordered :column="1">
        <a-descriptions-item v-for="channel in flightChannelResults" :key="channel.name" :label="channel.name">
          {{ channel.summary }}
        </a-descriptions-item>
      </a-descriptions>
    </a-card>

    <a-card v-if="task.taskFamily === 'OVERSIZE_BAGGAGE_HANDLING' && baggageResult" title="行李测量与超规判定" style="margin-top: 16px">
      <a-descriptions bordered :column="2">
        <a-descriptions-item label="长×宽×高">{{ baggageResult.length }}×{{ baggageResult.width }}×{{ baggageResult.height }} cm</a-descriptions-item>
        <a-descriptions-item label="重量">{{ baggageResult.weight }} kg</a-descriptions-item>
        <a-descriptions-item label="超规判定">
          <a-tag :color="baggageResult.isOversize === true ? 'red' : baggageResult.isOversize === false ? 'green' : 'default'">
            {{ baggageResult.isOversize === true ? '超规' : baggageResult.isOversize === false ? '非超规' : '待判定' }}
          </a-tag>
        </a-descriptions-item>
        <a-descriptions-item label="阈值">三边和 ＞ {{ baggageResult.dimensionThresholdCm }} cm 或重量 ＞ {{ baggageResult.weightThresholdKg }} kg</a-descriptions-item>
        <a-descriptions-item label="阈值来源" :span="2">{{ baggageResult.thresholdSource || '未记录' }}</a-descriptions-item>
      </a-descriptions>
    </a-card>

    <a-card v-if="task.taskFamily === 'OVERSIZE_BAGGAGE_HANDLING'"
            :title="isOversizeBaggage ? '超规行李办理说明与柜台引导' : '行李办理结果'"
            style="margin-top: 16px"
            data-testid="baggage-handling-instructions">
      <a-descriptions bordered :column="2">
        <a-descriptions-item label="临时业务号">
          <span data-testid="baggage-temp-id">{{ baggageTempId }}</span>
          <span style="margin-left: 8px; color: #8c8c8c; font-size: 12px">（脱敏临时业务识别码，不存储真实旅客身份）</span>
        </a-descriptions-item>
        <a-descriptions-item v-if="isOversizeBaggage" label="指定办理柜台">
          <span data-testid="target-counter">{{ targetCounterDisplay }}</span>
        </a-descriptions-item>
        <a-descriptions-item label="状态提示" :span="2">
          <a-alert :type="isOversizeBaggage ? 'warning' : baggageResult?.isOversize === false ? 'success' : 'info'" :message="baggageNoticeText" show-icon />
        </a-descriptions-item>
        <a-descriptions-item v-if="isOversizeBaggage" label="办理说明与托运须知" :span="2">
          <pre data-testid="handling-instructions-content" style="white-space: pre-wrap; font-family: inherit; margin: 0; background: #fafafa; padding: 12px; border-radius: 4px;">{{ baggageHandlingInstructions }}</pre>
        </a-descriptions-item>
      </a-descriptions>
    </a-card>

    <a-card v-if="task.taskFamily === 'SPECIAL_PASSENGER_SERVICE'"
            title="特殊旅客协助与陪同协同服务"
            style="margin-top: 16px"
            data-testid="special-passenger-service-card">
      <a-descriptions bordered :column="2">
        <a-descriptions-item label="服务临时识别码">
          <span data-testid="special-passenger-temp-id">{{ specialPassengerTempId }}</span>
          <span style="margin-left: 8px; color: #8c8c8c; font-size: 12px">（脱敏服务代号，不存储旅客真实身份信息）</span>
        </a-descriptions-item>
        <a-descriptions-item label="协助类型">
          <a-tag color="blue" data-testid="special-assistance-type">{{ specialAssistanceType }}</a-tag>
        </a-descriptions-item>
        <a-descriptions-item label="服务起点 / 会合地点">
          <span data-testid="special-passenger-origin">{{ specialPassengerOrigin }}</span>
        </a-descriptions-item>
        <a-descriptions-item label="服务目的地">
          <span data-testid="special-passenger-destination">{{ specialPassengerDestination }}</span>
        </a-descriptions-item>
        <a-descriptions-item label="会合与陪同状态" :span="2">
          <a-alert :type="specialPassengerStatusType" :message="specialPassengerStatusText" show-icon />
        </a-descriptions-item>
        <a-descriptions-item label="服务说明与协同保障" :span="2">
          <pre data-testid="special-passenger-instructions" style="white-space: pre-wrap; font-family: inherit; margin: 0; background: #fafafa; padding: 12px; border-radius: 4px;">{{ specialPassengerInstructions }}</pre>
        </a-descriptions-item>
      </a-descriptions>
    </a-card>

    <a-card title="事件时间线（只读，事件仅可追加不可修改删除，对应5.7.1）" style="margin-top: 16px">
      <a-timeline>
        <a-timeline-item v-for="e in events" :key="e.id">
          <div>
            {{ formatDateTime(e.occurredAt) }} - <b>{{ translateEventType(e.eventType) }}</b>
            <span v-if="e.reasonCode" style="margin-left: 6px; color: #fa8c16">（原因：{{ translateEventReasonCode(e.reasonCode) }}）</span>
            <span v-if="e.detailSummary">：{{ replaceDeviceCodesInText(e.detailSummary) }}</span>
          </div>
          <div
            v-for="call in eventModelCalls(e.id)"
            :key="call.id"
            style="margin-top: 8px; padding: 8px 12px; background: #f8fafc; border: 1px solid #e6f4ff; border-radius: 6px"
            data-testid="timeline-model-call-card"
          >
            <div style="display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 6px">
              <div>
                <a-tag :color="callTypeColor(call.callType)">{{ callTypeLabel(call.callType) }}</a-tag>
                <a-tag :color="call.status === 'SUCCESS' ? 'green' : 'red'">
                  {{ call.status === 'SUCCESS' ? '模型调用成功' : '模型调用失败' }}
                </a-tag>
                <span style="color: #262626; font-weight: 500">{{ call.modelName || '外部模型' }}</span>
                <span v-if="call.elapsedMs != null" style="margin-left: 10px; color: #595959; font-size: 12px">
                  耗时 {{ call.elapsedMs }} ms
                </span>
                <span v-if="call.inputTokens != null || call.outputTokens != null" style="margin-left: 10px; color: #595959; font-size: 12px">
                  Token：入 {{ call.inputTokens ?? 0 }} / 出 {{ call.outputTokens ?? 0 }} / 总 {{ call.totalTokens ?? ((call.inputTokens || 0) + (call.outputTokens || 0)) }}
                </span>
              </div>
              <a-button
                type="link"
                size="small"
                style="padding: 0"
                @click="toggleModelCallExpand(call.id)"
                data-testid="toggle-model-call-detail"
              >
                {{ expandedModelCallIds[call.id] ? '收起模型输入输出明细' : '展开模型输入输出明细' }}
              </a-button>
            </div>
            <div v-if="call.planRationale" style="margin-top: 4px; font-size: 12px; color: #595959">
              <b>规划理由：</b>{{ call.planRationale }}
            </div>
            <div v-if="call.errorMessage && call.status !== 'SUCCESS'" style="margin-top: 4px; font-size: 12px; color: #cf1322">
              <b>错误信息：</b>{{ call.errorMessage }}
            </div>
            <div v-if="expandedModelCallIds[call.id]" style="margin-top: 10px">
              <ModelCallDetailView :record="call" />
            </div>
          </div>
        </a-timeline-item>
      </a-timeline>
      <div v-if="unmatchedModelCalls.length" style="margin-top: 12px">
        <a-divider orientation="left" style="font-size: 13px">其他模型调用记录</a-divider>
        <div
          v-for="call in unmatchedModelCalls"
          :key="call.id"
          style="margin-top: 8px; padding: 8px 12px; background: #f8fafc; border: 1px solid #e6f4ff; border-radius: 6px"
        >
          <div style="display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 6px">
            <div>
              <a-tag :color="callTypeColor(call.callType)">{{ callTypeLabel(call.callType) }}</a-tag>
              <a-tag :color="call.status === 'SUCCESS' ? 'green' : 'red'">
                {{ call.status === 'SUCCESS' ? '模型调用成功' : '模型调用失败' }}
              </a-tag>
              <span>{{ call.modelName || '外部模型' }}</span>
              <span v-if="call.elapsedMs != null" style="margin-left: 10px; color: #595959; font-size: 12px">耗时 {{ call.elapsedMs }} ms</span>
            </div>
            <a-button type="link" size="small" style="padding: 0" @click="toggleModelCallExpand(call.id)">
              {{ expandedModelCallIds[call.id] ? '收起明细' : '展开明细' }}
            </a-button>
          </div>
          <div v-if="expandedModelCallIds[call.id]" style="margin-top: 10px">
            <ModelCallDetailView :record="call" />
          </div>
        </div>
      </div>
    </a-card>

    <a-card title="待人工处理" v-if="isOperator && task.status === 'PENDING_MANUAL'" style="margin-top: 16px">
      <a-space>
        <a-button @click="openSwitchBaselineModal">转基线执行</a-button>
        <a-button id="btn-retry-planning" type="primary" @click="openRetryModal">重试规划</a-button>
        <a-button @click="markFailedVisible = true" danger data-testid="mark-failed">置为失败</a-button>
        <a-button @click="terminateVisible = true" danger>终止任务</a-button>
      </a-space>
    </a-card>

    <!-- 对应5.5.6前置条件：PLANNING/SUPERVISING/PENDING_ASSIGNMENT/DOWNGRADING/EXECUTING均可终止，
         PENDING_MANUAL已在上方处置区提供终止入口，此处不重复展示 -->
    <a-card title="终止任务" v-else-if="isOperator && TERMINABLE_STATUSES.includes(task.status)" style="margin-top: 16px">
      <a-button danger @click="terminateVisible = true">终止任务</a-button>
    </a-card>

    <!-- 转基线执行必须填写处置原因（DEF-S3-062） -->
    <a-modal v-model:open="switchBaselineVisible" title="转基线执行" ok-text="确认转基线"
             :okButtonProps="{ id: 'btn-confirm-switch-baseline', loading: switchBaselineLoading, disabled: !switchBaselineReason.trim() }"
             @ok="handleConfirmSwitchBaseline">
      <p>任务将切换为基线模板重新规划并执行。请写明处置原因（1～200 字，必填）：</p>
      <a-textarea id="switch-baseline-reason" v-model:value="switchBaselineReason" :maxlength="200" :rows="3" show-count
                  data-testid="switch-baseline-reason" placeholder="请输入转基线处置原因" />
    </a-modal>

    <!-- 对应5.4.5异常路径4a与DEF-S3-091：待人工处理阶段允许操作员修改任务目标后重试规划，必须填写处置原因（DEF-S3-062） -->
    <a-modal v-model:open="retryModalVisible" title="重试规划" @ok="handleConfirmRetry" okText="确定" cancelText="取消"
             :okButtonProps="{ id: 'btn-confirm-retry', loading: retryLoading, disabled: !retryGoal.trim() || !retryReason.trim() }">
      <a-alert type="info" show-icon style="margin-bottom: 12px"
               message="修改目标并重试规划"
               description="可在重试前修改任务目标，系统将基于新目标重新进行目标理解与候选计划生成；原计划版本将完整保留在历史列表中。" />
      <a-form layout="vertical">
        <a-form-item label="任务目标（1~500字，必填）" required>
          <a-textarea id="retry-task-goal" v-model:value="retryGoal" :maxlength="500" :auto-size="{ minRows: 3, maxRows: 6 }" show-count placeholder="请输入修改后的任务目标" />
        </a-form-item>
        <a-form-item label="处置原因（1~200字，必填）" required>
          <a-input id="retry-reason" v-model:value="retryReason" :maxlength="200" placeholder="请输入处置原因" />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 对应5.5.6业务规则1/5：原因1~200字+二次确认缺一不可；责任边界固定文案，人工终止不等同于设备安全急停 -->
    <a-modal v-model:open="terminateVisible" title="人工终止任务" @ok="handleTerminate"
             :okButtonProps="{ id: 'btn-confirm-terminate', disabled: !confirmed || !terminateReason || !terminateReason.trim() }">
      <a-alert type="warning" show-icon style="margin-bottom: 12px"
               message="责任边界提示"
               description="人工终止仅停止后续业务步骤下发并释放设备占用，不等同于设备安全急停；已完成步骤结果保留，不回滚不补偿。请核实设备现场实际状态。" />
      <a-form layout="vertical">
        <a-form-item label="终止原因（1~200字，必填）" required>
          <a-textarea id="terminate-reason-input" v-model:value="terminateReason" :maxlength="200" show-count placeholder="请输入终止原因（1~200字）" />
        </a-form-item>
        <a-form-item>
          <a-checkbox id="terminate-confirm-checkbox" v-model:checked="confirmed">
            我已阅读并确认上述责任边界提示，确认终止此任务
          </a-checkbox>
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 置为失败不可逆，必须写明原因；原因会进入任务事件和操作记录（DEF-S3-062） -->
    <a-modal v-model:open="markFailedVisible" title="将任务置为失败" ok-text="确认置为失败" ok-type="danger"
             :okButtonProps="{ id: 'btn-confirm-mark-failed', disabled: !markFailedReason.trim() }" @ok="handleMarkFailed">
      <p>置为失败后任务进入终态，无法再转基线或重试规划。请写明处置原因（1～200 字，必填）：</p>
      <a-textarea v-model:value="markFailedReason" :maxlength="200" :rows="3" show-count data-testid="mark-failed-reason" placeholder="请输入置为失败原因" />
    </a-modal>

    <!-- 基线模板只读详情弹窗（DEF-S3-067） -->
    <a-modal
      v-model:open="templateModalVisible"
      title="基线模板详情（只读）"
      width="900px"
      :footer="null"
    >
      <div v-if="templateModalLoading" style="text-align: center; padding: 32px">
        <a-spin />
      </div>
      <template v-else-if="templateModalTarget">
        <a-descriptions bordered :column="2" size="small" style="margin-bottom: 16px">
          <a-descriptions-item label="模板名称">{{ templateModalTarget.templateName }}</a-descriptions-item>
          <a-descriptions-item label="模板意图">{{ templateModalTarget.templateIntent }}</a-descriptions-item>
          <a-descriptions-item label="模板版本">{{ formatVersion(templateModalTarget?.templateVersion) }}</a-descriptions-item>
          <a-descriptions-item label="模板状态">{{ templateModalTarget.templateStatus }}</a-descriptions-item>
          <a-descriptions-item label="步骤数量">{{ (templateModalTarget.steps || []).length }} / 5</a-descriptions-item>
          <a-descriptions-item label="模板属性">{{ templateModalTarget.isPreset ? '预置任务族模板' : '自定义模板' }}</a-descriptions-item>
        </a-descriptions>

        <a-divider orientation="left">模板输入参数</a-divider>
        <a-table
          :dataSource="templateModalTarget.inputParams || []"
          :columns="[
            { title: '参数名称', dataIndex: 'name' },
            { title: '类型', dataIndex: 'type' },
            { title: '必填', dataIndex: 'required', customRender: ({ text }) => text ? '是' : '否' },
            { title: '默认值', dataIndex: 'defaultValue', customRender: ({ text }) => text ?? '—' },
            { title: '取值范围/说明', dataIndex: 'range', customRender: ({ text }) => text || '—' }
          ]"
          :pagination="false"
          size="small"
          :rowKey="(r, idx) => r.name || idx"
          style="margin-bottom: 16px"
        />

        <a-divider orientation="left">步骤（顺序执行，最多5个）</a-divider>
        <div
          v-for="(step, idx) in (templateModalTarget.steps || [])"
          :key="step.stepSeq || idx"
          style="border: 1px solid #f0f0f0; border-radius: 4px; padding: 12px; margin-bottom: 12px; background: #fafafa"
        >
          <div style="font-weight: bold; margin-bottom: 8px">步骤 {{ step.stepSeq || (idx + 1) }}</div>
          <a-descriptions size="small" :column="2" bordered style="margin-bottom: 8px">
            <a-descriptions-item label="步骤所需能力">{{ capabilityLabel(step.capabilityType) || step.capabilityType }}</a-descriptions-item>
            <a-descriptions-item label="步骤超时时间（10~600秒）">{{ step.stepTimeout }} 秒</a-descriptions-item>
            <a-descriptions-item label="步骤完成条件" :span="2">{{ step.completionCondition }}</a-descriptions-item>
          </a-descriptions>

          <div style="font-weight: bold; margin: 8px 0 4px 0">参数映射：</div>
          <a-table
            :dataSource="step.paramMapping || []"
            :columns="[
              { title: '本步骤参数(target)', dataIndex: 'target' },
              { title: '来源(source)', dataIndex: 'source' }
            ]"
            :pagination="false"
            size="small"
            :rowKey="(r, i) => r.target || i"
          />
        </div>

        <div style="text-align: right; margin-top: 16px">
          <a-button @click="templateModalVisible = false">关闭</a-button>
        </div>
      </template>
    </a-modal>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '../../store/auth'
import { message } from 'ant-design-vue'
import { taskProgress, progressText } from '../../utils/taskProgress'
import { templateReference, matchBasis } from '../../utils/downgradeMatch'
import { getBaselineTemplate } from '../../api/baseline'
import { capabilityLabel, replaceCapabilityCodesInText } from '../../constants/capability'
import {
  translateEventType,
  translateEventReasonCode,
  translateTaskFamilyName,
  resolvePoiDisplayName,
  formatStepInputParamEntries
} from '../../constants/taskDisplay'
import { listTaskDefinitions } from '../../api/taskDefinition'
import request from '../../api/request'
import { getTask, getTaskEvents, getPlanVersions, getContextSnapshots, getStepAssignments, getTaskModelCalls, clarifyTask, manualAction, terminateTask, getMapLayout } from '../../api/task'
import ModelCallDetailView from '../../components/ModelCallDetailView.vue'
import { formatDateTime } from '../../utils/dateTime'
import { useNavigationStore } from '../../store/navigation'

const authStore = useAuthStore()
const navigationStore = useNavigationStore()
const isOperator = computed(() => authStore.role === 'OPERATOR')
const route = useRoute()
const router = useRouter()
const taskId = route.params.taskId
const task = ref(null)
const events = ref([])
const modelCalls = ref([])
const expandedModelCallIds = ref({})
const planVersions = ref([])

function toggleModelCallExpand(id) {
  expandedModelCallIds.value = {
    ...expandedModelCallIds.value,
    [id]: !expandedModelCallIds.value[id]
  }
}

function callTypeLabel(type) {
  if (type === 'GOAL_UNDERSTANDING') return '目标理解'
  if (type === 'PLAN_GENERATION') return '计划生成'
  if (type === 'REPLANNING') return '局部重规划'
  return type || '模型调用'
}

function callTypeColor(type) {
  if (type === 'GOAL_UNDERSTANDING') return 'blue'
  if (type === 'PLAN_GENERATION') return 'geekblue'
  if (type === 'REPLANNING') return 'orange'
  return 'default'
}

const modelCallEventMapping = computed(() => {
  const byEvent = {}
  const unmatched = []
  const eventList = events.value || []
  const eventIdSet = new Set(eventList.map(e => e.id))
  const usedFallbackEvents = new Set()

  const matchTypesFor = (callType) => {
    if (callType === 'GOAL_UNDERSTANDING') return ['GOAL_CLARIFIED', 'GOAL_UNDERSTANDING_FAILED']
    if (callType === 'PLAN_GENERATION') return ['PLAN_GENERATED', 'PLAN_VALIDATED']
    if (callType === 'REPLANNING') return ['REPLAN_FAILED', 'PLAN_VALIDATED', 'REPLANNING_TRIGGERED']
    return []
  }

  for (const call of (modelCalls.value || [])) {
    let targetEventId = call.taskEventId && eventIdSet.has(call.taskEventId) ? call.taskEventId : null
    if (!targetEventId) {
      const allowedTypes = matchTypesFor(call.callType)
      const fallback = eventList.find(ev => allowedTypes.includes(ev.eventType) && !usedFallbackEvents.has(ev.id))
      if (fallback) {
        targetEventId = fallback.id
        usedFallbackEvents.add(fallback.id)
      }
    }
    if (targetEventId) {
      if (!byEvent[targetEventId]) byEvent[targetEventId] = []
      byEvent[targetEventId].push(call)
    } else {
      unmatched.push(call)
    }
  }
  return { byEvent, unmatched }
})

function eventModelCalls(eventId) {
  return modelCallEventMapping.value.byEvent[eventId] || []
}

const unmatchedModelCalls = computed(() => modelCallEventMapping.value.unmatched)
const activePlanTab = ref(1)
function priorPlanVersion(pv) {
  if (!planVersions.value || planVersions.value.length <= 1) return null
  const prior = planVersions.value.filter((v) => v.versionNo < pv.versionNo)
  return prior.length ? prior[prior.length - 1] : null
}
const contextSnapshots = ref([])
const stepAssignments = ref([])
const deviceNameMap = ref({})
const mapPois = ref([])
const taskDefinitions = ref([])

function taskFamilyLabel(family) {
  return translateTaskFamilyName(family, taskDefinitions.value)
}

function poiLabel(loc) {
  return resolvePoiDisplayName(loc, mapPois.value)
}

function stepInputParamEntries(record) {
  return formatStepInputParamEntries(record, mapPois.value)
}

function resolveDeviceName(code) {
  if (!code) return ''
  return deviceNameMap.value[code] || code
}

function replaceDeviceCodesInText(text) {
  if (!text) return text
  let out = String(text)
  const entries = Object.entries(deviceNameMap.value).sort((a, b) => b[0].length - a[0].length)
  for (const [code, name] of entries) {
    if (code && name && out.includes(code)) {
      out = out.split(code).join(name)
    }
  }
  return replaceCapabilityCodesInText(out)
}
const currentSteps = computed(() => planVersions.value.find(p => p.id === task.value?.currentPlanVersionId)?.planSteps || [])
const progress = computed(() => taskProgress(currentSteps.value, stepAssignments.value))
const progressLabel = computed(() => progressText(progress.value))
const baggageResult = computed(() => {
  const fromStep = stepAssignments.value
    .find(a => currentSteps.value.find(s => s.stepSeq === a.stepSeq)?.capabilityType === 'CAP_BAGGAGE_MEASURE')?.outputParams
  if (fromStep && (fromStep.length != null || fromStep.isOversize != null)) {
    return fromStep
  }
  const sp = task.value?.sceneParams
  if (sp && (sp.length != null || sp.isOversize != null || sp.measurement != null)) {
    return {
      length: sp.length != null ? sp.length : (sp.measurement?.length),
      width: sp.width != null ? sp.width : (sp.measurement?.width),
      height: sp.height != null ? sp.height : (sp.measurement?.height),
      weight: sp.weight != null ? sp.weight : (sp.measurement?.weight),
      isOversize: sp.isOversize != null ? sp.isOversize : (sp.measurement?.isOversize),
      dimensionThresholdCm: sp.dimensionThresholdCm || 158,
      weightThresholdKg: sp.weightThresholdKg ?? '未记录',
      thresholdSource: sp.thresholdSource || '航司超规行李标准'
    }
  }
  return fromStep || null
})

const isOversizeBaggage = computed(() => {
  if (task.value?.taskFamily !== 'OVERSIZE_BAGGAGE_HANDLING') return false
  return baggageResult.value?.isOversize === true
})

const baggageTempId = computed(() => {
  return task.value?.sceneParams?.tempBusinessId || task.value?.sceneParams?.baggageId || ('BAG-' + (task.value?.id || ''))
})

const targetCounterDisplay = computed(() => {
  return poiLabel(task.value?.sceneParams?.targetCounter || '超规行李托运处')
})

const baggageNoticeText = computed(() => {
  if (typeof baggageResult.value?.isOversize !== 'boolean') {
    return '尚无有效的行李测量判定结果。'
  }
  if (!isOversizeBaggage.value) {
    return '行李规格尺寸及重量在正常限额范围内，无需转运至超规专柜。'
  }
  return '该行李已超出标准托运限额（长宽高合计超限或单件超重），请核对告警步骤执行结果并按专柜指引办理。'
})

const baggageHandlingInstructions = computed(() => {
  return `【超规行李办理流程】
1. 前往指定超规行李专柜（${targetCounterDisplay.value}）进行人工复核与二次称重。
2. 出示临时业务识别码（${baggageTempId.value}），核对托运凭证。
3. 按照航空公司超限行李费率标准现场补缴逾重/超规附加费。
4. 完成人工加固或打包（如适用）并领取超规行李提取凭证。

【注意事项与托运须知】
- 严禁在托运行李中夹带锂电池、移动电源、易燃易爆等违禁品。
- 异形或易碎超规行李需签署免责托运声明。
- 现场智能服务终端与导引机器人持续提供路线指引与状态播报。`
})

const specialPassengerTempId = computed(() => {
  return task.value?.sceneParams?.tempBusinessId || task.value?.sceneParams?.serviceId || ('SP-' + (task.value?.id || ''))
})

const specialAssistanceType = computed(() => {
  const rounds = task.value?.sceneParams?.clarificationAnswers
  if (Array.isArray(rounds)) {
    const answer = [...rounds].reverse()
      .find(round => round.answers?.['请补充协助类型（如轮椅、视障或听障陪同）']?.trim())
    if (answer) return answer.answers['请补充协助类型（如轮椅、视障或听障陪同）']
  }
  return task.value?.sceneParams?.assistanceType || '轮椅协助 / 特殊旅客陪同'
})

const specialPassengerOrigin = computed(() => {
  const raw = task.value?.sceneParams?.origin || task.value?.sceneParams?.startLocation || task.value?.goalParsingResult?.origin
  return raw ? poiLabel(raw) : '未记录'
})

const specialPassengerDestination = computed(() => {
  const raw = task.value?.sceneParams?.destination || task.value?.sceneParams?.targetLocation || task.value?.goalParsingResult?.destination
  return raw ? poiLabel(raw) : '未记录'
})

const specialPassengerStatusType = computed(() => {
  if (task.value?.status === 'COMPLETED') return 'success'
  if (task.value?.status === 'FAILED') return 'error'
  if (task.value?.status === 'PENDING_MANUAL') return 'warning'
  return 'info'
})

const specialPassengerStatusText = computed(() => {
  if (task.value?.status === 'COMPLETED') {
    const arrival = stepAssignments.value.find(a =>
      a.outputParams?.arrivalLocation
      && (a.outputParams.arrivalLocation === specialPassengerOrigin.value
        || poiLabel(a.outputParams.arrivalLocation) === specialPassengerOrigin.value)
      && a.outputParams?.arrivalStatus === 'ARRIVED' && a.stepStatus === 'COMPLETED')
    return arrival ? `机器人已到达会合点 ${specialPassengerOrigin.value}，陪同任务已完成。`
      : '陪同任务已完成，未记录机器人到达会合点的反馈。'
  }
  if (task.value?.status === 'PENDING_MANUAL') {
    return task.value?.failureReason || '任务待人工处理，请核对各步骤反馈后接续服务。'
  }
  if (task.value?.status === 'FAILED') return task.value?.failureReason || '特殊旅客服务失败。'
  if (task.value?.status === 'MANUAL_TERMINATED') return '特殊旅客服务已人工终止。'
  if (task.value?.status !== 'EXECUTING') return '特殊旅客服务准备中，请核对任务状态及步骤反馈。'
  return '特殊旅客协同服务执行中：智慧航显与移动机器人协同保障旅客出行。'
})

const specialPassengerInstructions = computed(() => {
  return `【特殊旅客服务保障指引】
1. 服务类型：${specialAssistanceType.value}（服务代号：${specialPassengerTempId.value}）。
2. 会合地点：前往指定会合点（${specialPassengerOrigin.value}），现场智慧航显持续提供服务对接提示。
3. 行程陪同：移动服务机器人由会合点引导陪同至目的地（${specialPassengerDestination.value}）。
4. 隐私保护：系统仅记录服务必要起终点与协助类型，严格遵守民航旅客隐私保护规范，不采集和留存真实旅客身份。`
})
const flightChannelResults = computed(() => [
  { name: '航延屏', capabilities: ['CAP_FLIGHT_UPDATE'] },
  { name: '智慧航显', capabilities: ['CAP_INFO_DISPLAY'] },
  { name: '机器人', capabilities: ['CAP_NOTIFICATION', 'CAP_NAVIGATION'] }
].map(channel => {
  const assignments = stepAssignments.value.filter(a => channel.capabilities.includes(
    currentSteps.value.find(s => s.stepSeq === a.stepSeq)?.capabilityType))
  return { name: channel.name, summary: assignments.length
    ? assignments.map(flightAssignmentSummary).join('；')
    : '未覆盖（计划缺少该渠道）' }
}))
// 从异常列表跳转时带?step=n，滚动并高亮对应步骤（DEF-S3-064 / JSAICCSKCX-139）
function parseHighlightStep(raw) {
  const val = Array.isArray(raw) ? raw[0] : raw
  if (val === undefined || val === null || val === '') return null
  const num = Number(val)
  return Number.isFinite(num) ? num : null
}
const highlightStep = ref(parseHighlightStep(route.query.step))
const retryModalVisible = ref(false)
const retryGoal = ref('')
const retryReason = ref('')
const retryLoading = ref(false)
const terminateVisible = ref(false)
const terminateReason = ref('')
const confirmed = ref(false)
const clarificationAnswers = ref({})
const clarifying = ref(false)
let pollTimer = null

/** 可终止状态：PLANNING/SUPERVISING/PENDING_ASSIGNMENT/DOWNGRADING/EXECUTING/PENDING_MANUAL（对应5.5.6前置条件） */
const TERMINABLE_STATUSES = ['PLANNING', 'SUPERVISING', 'PENDING_ASSIGNMENT', 'DOWNGRADING', 'EXECUTING', 'PENDING_MANUAL']

const stepAssignmentColumns = [
  { title: '步骤', dataIndex: 'stepSeq' },
  { title: '分配设备', dataIndex: 'deviceAgentCode' },
  { title: '指令编号', dataIndex: 'commandId' },
  { title: '步骤状态', dataIndex: 'stepStatus' },
  { title: '重试次数', dataIndex: 'retryCount' },
  { title: '执行结果', dataIndex: 'executionResult' },
  { title: '承接响应时间', dataIndex: 'acceptanceResponseTime' },
  { title: '下发时间', dataIndex: 'dispatchedAt', customRender: ({ text }) => formatDateTime(text) },
  { title: '反馈时间', dataIndex: 'feedbackAt', customRender: ({ text }) => formatDateTime(text) }
]

function formatAcceptanceTime(record) {
  if (record.acceptanceResponseTime) return record.acceptanceResponseTime
  if (record.acceptanceDurationMs != null) return record.acceptanceDurationMs + 'ms'
  const reqEvent = (events.value || []).find(e => e.eventType === 'AGENT_ASSIGNMENT_REQUESTED' && e.detailSummary && e.detailSummary.includes(`步骤${record.stepSeq}`))
  const accEvent = (events.value || []).find(e => (e.eventType === 'AGENT_ASSIGNED' || e.eventType === 'AGENT_REJECTED') && e.detailSummary && e.detailSummary.includes(`步骤${record.stepSeq}`))
  if (reqEvent && accEvent) {
    const diff = Math.max(0, new Date(accEvent.occurredAt).getTime() - new Date(reqEvent.occurredAt).getTime())
    return diff + 'ms'
  }
  return '-'
}

const statusOptions = [
  { key: 'PLANNING', label: '待规划' }, { key: 'SUPERVISING', label: '监督判定中' },
  { key: 'PENDING_ASSIGNMENT', label: '待分配' }, { key: 'DOWNGRADING', label: '降级执行中' },
  { key: 'EXECUTING', label: '执行中' }, { key: 'COMPLETED', label: '已完成' },
  { key: 'FAILED', label: '失败' }, { key: 'PENDING_MANUAL', label: '待人工处理' },
  { key: 'MANUAL_TERMINATED', label: '人工终止' }
]
const stepColumns = [
  { title: '步骤', dataIndex: 'stepSeq', width: 60 },
  { title: '步骤目标', dataIndex: 'stepGoal', width: 170 },
  { title: '所需能力', dataIndex: 'capabilityType', width: 110, customRender: ({ text }) => capabilityLabel(text) },
  { title: '输入参数', dataIndex: 'inputParams', width: 240 },
  { title: '参数来源', key: 'paramSource', width: 120 },
  { title: '候选设备', key: 'candidates', width: 120 },
  { title: '前置条件', dataIndex: 'precondition', width: 120 },
  { title: '完成条件', dataIndex: 'completionCondition', width: 130 },
  { title: '失败处理', dataIndex: 'failureHandling', width: 130 }
]

function statusLabel(status) {
  return statusOptions.find((s) => s.key === status)?.label || status
}
function sourceLabel(source) {
  return source === 'BASELINE_TEMPLATE' ? '基线模板' : '自主规划'
}
function parseSnapshotJson(val, fallback) {
  if (val == null || val === '') return fallback
  if (typeof val === 'string') {
    try { return JSON.parse(val) } catch { return fallback }
  }
  return val
}
function formatCapabilityCoverage(coverage) {
  const parsed = parseSnapshotJson(coverage, null)
  if (!parsed || typeof parsed !== 'object') return '—'
  const available = (parsed.available || []).map(capabilityLabel).join('、') || '无'
  const missing = (parsed.missing || []).map(capabilityLabel).join('、') || '无'
  return `可用：${available}；缺失：${missing}`
}
const snapshotAgentColumns = [
  { title: '代理编号', dataIndex: 'agentId', width: 150 },
  { title: '设备编号', dataIndex: 'deviceCode', width: 140 },
  { title: '设备类型', dataIndex: 'deviceTypeText', width: 140 },
  { title: '在线状态', dataIndex: 'onlineStatusText', width: 90 },
  { title: '负载', dataIndex: 'workloadText', width: 80 },
  { title: '可用时间', dataIndex: 'availableTimeText', width: 155 },
  { title: '位置', dataIndex: 'locationText', width: 140 },
  { title: '具备能力', dataIndex: 'capabilitiesText' }
]
function formatSnapshotAgents(agents) {
  const list = parseSnapshotJson(agents, [])
  if (!Array.isArray(list)) return []
  return list.map((agent) => {
    const caps = Array.isArray(agent.capabilities) ? agent.capabilities.map(capabilityLabel) : []
    const loc = agent.location
    const locationText = loc
      ? [loc.zone, (loc.x != null && loc.y != null) ? `(${loc.x}, ${loc.y})` : ''].filter(Boolean).join(' ')
      : '—'
    const onlineStatusText = agent.onlineStatus === 'ONLINE' ? '在线' : (agent.onlineStatus || '—')
    const workloadMap = { IDLE: '空闲', BUSY: '忙碌', EXECUTING: '执行中' }
    const workloadText = workloadMap[agent.workload] || agent.workload || '—'
    const availableTimeText = agent.availableUntil
      ? (agent.workload === 'IDLE' ? `立即可用（${formatDateTime(agent.availableUntil)}）` : formatDateTime(agent.availableUntil))
      : (agent.workload === 'IDLE' ? '立即可用' : '—')
    return {
      ...agent,
      deviceTypeText: agent.simulatedDeviceType || agent.deviceTypeCode || '—',
      onlineStatusText,
      workloadText,
      availableTimeText,
      locationText: locationText || '—',
      capabilities: caps,
      capabilitiesText: caps.length ? caps.join('、') : '—',
      capabilitySchemas: Array.isArray(agent.capabilitySchemas)
        ? agent.capabilitySchemas.map((s) => ({ ...s, capabilityType: capabilityLabel(s.capabilityType) }))
        : agent.capabilitySchemas
    }
  })
}
const VALIDATION_ERROR_TYPE_LABELS = {
  STRUCTURAL: '结构校验',
  STRUCTURE: '结构校验',
  CAPABILITY: '能力校验',
  CONSTRAINT: '约束校验'
}
const VALIDATION_REASON_CODE_LABELS = {
  ERR_BAGGAGE_BRANCH_ORDER: '行李测量分支步骤顺序不合法',
  ERR_CAPABILITY_GAP: '所需设备能力缺失',
  ERR_CAPABILITY_NOT_IN_TASK_DEFINITION: '能力超出任务定义允许范围',
  ERR_CAPABILITY_PARAMETER_INVALID: '能力输入参数缺失或不合法',
  ERR_COMPLETION_CONDITION_CONFLICT: '步骤完成条件冲突或缺失',
  ERR_CROSS_ZONE_FIXED_DEVICE: '固定设备不可跨隔离区提供服务',
  ERR_CROSS_ZONE_UNREACHABLE: '跨隔离区路径不可达',
  ERR_LOCATION_OUT_OF_MAP: '目标坐标超出室内地图有效范围',
  ERR_MAX_DISTANCE_EXCEEDED: '超出设备最大服务距离限制',
  ERR_MOTION_SAFETY_FIELD: '包含禁止下发的运动安全控制字段',
  ERR_NO_ONLINE_CANDIDATE: '无在线空闲候选设备代理',
  ERR_REQUIRED_CHANNEL_MISSING: '缺少任务必需的发布或通知渠道',
  ERR_RESOURCE_CONFLICT: '设备资源冲突',
  ERR_STEP_DEPENDENCY_ORDER: '步骤前置依赖顺序不合法',
  ERR_STEP_DUPLICATE_SEQ: '步骤序号重复',
  ERR_STEP_FIELD_MISSING: '步骤必填字段缺失',
  ERR_STEP_LIMIT_EXCEEDED: '可执行步骤数超过 5 步上限',
  ERR_STEP_LOOP_DETECTED: '检测到步骤循环依赖',
  ERR_TASK_DEFINITION_CONSTRAINT: '不满足旅客服务任务定义约束'
}
function formatValidationErrorType(errorType) {
  return VALIDATION_ERROR_TYPE_LABELS[errorType] || errorType || '校验异常'
}
function formatValidationReasonCode(code) {
  if (!code) return '未知原因'
  const zh = VALIDATION_REASON_CODE_LABELS[code]
  return zh ? `${code}（${zh}）` : code
}
function formatFailedAgentCodes(failed) {
  const list = parseSnapshotJson(failed, [])
  return Array.isArray(list) ? list : []
}
function recommendedActionText(pv) {
  const action = pv?.recommendedAction || (pv?.riskLevel === 'LOW' ? 'AUTO_EXECUTE' : pv?.riskLevel === 'HIGH' ? 'BASELINE_DOWNGRADE' : 'MANUAL_HANDLING')
  return action === 'AUTO_EXECUTE' ? '自动执行' : action === 'BASELINE_DOWNGRADE' ? '基线降级' : '转人工处理'
}
// DEF-S3-036：规划说明、参数来源与步骤候选设备，仅取页面已有的计划版本与上下文快照数据
function executableStepCount(pv) {
  if (!Array.isArray(pv?.planSteps)) return 0
  return pv.planSteps.filter((s) => !s.conditionNode && s.nodeType !== 'CONDITION' && s.stepType !== 'CONDITION').length
}
function planNote(pv) {
  const n = executableStepCount(pv)
  if (pv.source === 'BASELINE_TEMPLATE') return `基线模板${pv.snapshotId ? '（' + pv.snapshotId + '）' : ''}生成的 ${n} 步计划`
  const conf = pv.confidence != null ? `，置信度 ${pv.confidence}` : ''
  return `规划模型依据上下文快照${pv.snapshotId ? ' ' + pv.snapshotId : ''}生成 ${n} 步候选计划${conf}`
}
function paramSourceOf(pv, step) {
  if (pv.source === 'BASELINE_TEMPLATE') return '基线模板参数映射/任务场景参数'
  return Object.keys(step.inputParams || {}).length ? '规划模型依据任务目标与场景参数生成' : '无输入参数'
}
function candidatesOf(pv, step) {
  const snap = contextSnapshots.value.find((s) => s.snapshotCode === pv.snapshotId)
  let agents = snap?.agents
  if (typeof agents === 'string') {
    try { agents = JSON.parse(agents) } catch (e) { agents = [] }
  }
  if (!Array.isArray(agents)) agents = []
  const names = agents
    .filter((a) => a.onlineStatus === 'ONLINE' && (a.capabilities || []).includes(step.capabilityType))
    .map((a) => a.deviceName || resolveDeviceName(a.agentId) || a.agentId)
  return names.length ? names.join('，') : '无在线候选设备（或快照不可用）'
}
function checkLabel(result) {
  if (!result) return '未执行'
  return result === 'PASS' ? '通过' : '不通过'
}
const ABNORMAL_STEP_STATUSES = new Set(['FAILED', 'TIMEOUT', 'ERROR', 'REJECTED', 'ABNORMAL'])
function isHighlightedStep(record) {
  return highlightStep.value != null && Number(record?.stepSeq) === highlightStep.value
}
function stepAssignmentRowClassName(record) {
  if (isHighlightedStep(record)) return 'step-row-highlighted'
  if (ABNORMAL_STEP_STATUSES.has(record?.stepStatus)) return 'step-row-abnormal'
  return ''
}
function stepStatusLabel(status) {
  const map = {
    PENDING_ASSIGNMENT: '待分配',
    EXECUTING: '执行中',
    COMPLETED: '已完成',
    FAILED: '失败',
    TIMEOUT: '已超时',
    ERROR: '异常',
    REJECTED: '已拒绝',
    ABNORMAL: '异常',
    FROZEN: '已冻结',
    SKIPPED: '条件分支跳过'
  }
  return map[status] || status
}
function stepStatusColor(status) {
  const map = {
    PENDING_ASSIGNMENT: 'blue',
    EXECUTING: 'processing',
    COMPLETED: 'green',
    FAILED: 'red',
    TIMEOUT: 'volcano',
    ERROR: 'red',
    REJECTED: 'red',
    ABNORMAL: 'volcano',
    FROZEN: 'default',
    SKIPPED: 'default'
  }
  return map[status] || 'default'
}
function flightAssignmentSummary(assignment) {
  if (assignment.stepStatus === 'SKIPPED' && assignment.reasonCode === 'FLIGHT_CHANNEL_UNAVAILABLE') {
    return '未覆盖（无在线空闲的正确渠道设备）'
  }
  const started = Date.parse(assignment.dispatchedAt)
  const ended = Date.parse(assignment.feedbackAt)
  const responseTime = Number.isFinite(started) && Number.isFinite(ended)
    ? `，响应时长 ${Math.max(0, ((ended - started) / 1000)).toFixed(1)} 秒` : ''
  return `${resolveDeviceName(assignment.deviceAgentCode) || '未分配'}：${stepStatusLabel(assignment.stepStatus)}`
    + `${assignment.feedbackAt ? `，完成时间 ${formatDateTime(assignment.feedbackAt)}${responseTime}` : ''}`
}

// 详情不存在（404，如已归档或编号错误）时提示并回到任务列表，不停留在空白的缺失记录页（DEF-S3-007）。
// 只处理404；403等其它错误仍走全局拦截器，不在这里吞掉。
let unmounted = false
let polling = false
let leaving = false
function stopPoll() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}
function leaveIfMissing(error) {
  if (error?.response?.status !== 404 || leaving) return false
  leaving = true
  stopPoll()
  message.warning(`任务#${taskId}不存在或已归档，已返回上一级`)
  navigationStore.goBack(router, '/tasks', { replace: true })
  return true
}

async function fetchAll() {
  if (unmounted) return
  let taskResp, eventsResp, planResp, snapResp, stepResp, sitResp, mapResp, defResp, modelCallsResp
  try {
    [taskResp, eventsResp, planResp, snapResp, stepResp, sitResp, mapResp, defResp, modelCallsResp] = await Promise.all([
      getTask(taskId, { silent: true }), getTaskEvents(taskId), getPlanVersions(taskId), getContextSnapshots(taskId), getStepAssignments(taskId),
      request.get('/situation/snapshot', { silent: true }).catch(() => ({ data: { agents: [] } })),
      getMapLayout().catch(() => ({ data: { pois: [] } })),
      listTaskDefinitions().catch(() => ({ data: [] })),
      getTaskModelCalls(taskId).catch(() => ({ data: [] }))
    ])
  } catch (e) {
    const status = e?.response?.status
    if (status === 401 || status === 403) stopPoll()
    if (unmounted) return
    if (leaveIfMissing(e)) return
    // getTask 为让404由本页处理而设为静默，其它错误（403、500、网络）要在这里补回提示，不能被一并吞掉。
    // 403 沿用全局口径的提示文案；其余用后端返回的消息。
    if (e?.config?.silent) {
      if (status === 403) message.error({ content: '无权限访问，该操作需要更高权限角色', key: 'auth-forbidden' })
      else if (status !== 401) message.error(e?.response?.data?.message || '请求失败，请稍后重试')
    }
    throw e
  }
  if (unmounted) return
  const map = {}
  for (const a of (sitResp?.data?.agents || sitResp?.data?.devices || [])) {
    if (a.agentId && a.deviceName) map[a.agentId] = a.deviceName
    if (a.deviceCode && a.deviceName) map[a.deviceCode] = a.deviceName
  }
  for (const s of (snapResp?.data || [])) {
    let agents = s?.agents
    if (typeof agents === 'string') { try { agents = JSON.parse(agents) } catch { agents = [] } }
    if (Array.isArray(agents)) {
      for (const a of agents) {
        if (a.agentId && a.deviceName) map[a.agentId] = a.deviceName
        if (a.deviceCode && a.deviceName) map[a.deviceCode] = a.deviceName
      }
    }
  }
  deviceNameMap.value = map
  mapPois.value = mapResp?.data?.pois || []
  taskDefinitions.value = defResp?.data || []
  task.value = taskResp.data
  events.value = eventsResp.data
  modelCalls.value = modelCallsResp?.data || []
  planVersions.value = planResp.data
  if (planResp.data?.length) {
    activePlanTab.value = planResp.data[planResp.data.length - 1].versionNo
  }
  contextSnapshots.value = snapResp.data
  stepAssignments.value = stepResp.data
  await loadTemplates(planResp.data)
  scrollToHighlightedStep()
}

// 基线计划版本用到的模板详情（只取一次）；取不到时页面仍显示模板编号，匹配依据标为不匹配而不是默认通过
const templates = ref({})
async function loadTemplates(versions) {
  const ids = [...new Set((versions || []).filter(v => v.source === 'BASELINE_TEMPLATE' && v.baselineTemplateId)
    .map(v => v.baselineTemplateId))].filter(id => !(id in templates.value))
  await Promise.all(ids.map(async (id) => {
    try { templates.value = { ...templates.value, [id]: (await getBaselineTemplate(id)).data } }
    catch (e) { templates.value = { ...templates.value, [id]: null } }
  }))
}
const templateRefOf = (pv) => templateReference(pv, templates.value[pv.baselineTemplateId])
const matchRowsOf = (pv) => matchBasis(task.value, pv, templates.value[pv.baselineTemplateId])

let scrolled = false
function scrollToHighlightedStep() {
  if (scrolled || highlightStep.value == null) return
  nextTick(() => {
    const el = document.getElementById(`step-${highlightStep.value}`)
    if (el) {
      el.scrollIntoView({ behavior: 'smooth', block: 'center' })
      scrolled = true
    }
  })
}

watch(() => route.query.step, (newStep) => {
  highlightStep.value = parseHighlightStep(newStep)
  scrolled = false
  if (highlightStep.value != null && stepAssignments.value.length) {
    scrollToHighlightedStep()
  }
})

const switchBaselineVisible = ref(false)
const switchBaselineReason = ref('')
const switchBaselineLoading = ref(false)

function openSwitchBaselineModal() {
  switchBaselineReason.value = ''
  switchBaselineVisible.value = true
}

async function handleConfirmSwitchBaseline() {
  const cleanReason = switchBaselineReason.value?.trim()
  if (!cleanReason) {
    message.warning('请填写转基线的处置原因')
    return
  }
  switchBaselineLoading.value = true
  try {
    const response = await manualAction(taskId, 'SWITCH_TO_BASELINE', cleanReason)
    switchBaselineVisible.value = false
    switchBaselineReason.value = ''
    await fetchAll()
    if (response.data.status === 'PENDING_MANUAL') {
      message.warning(response.data.failureReason || '转基线未通过校验，任务仍待人工处理')
    } else {
      message.success('已转基线执行')
    }
  } catch (err) {
    // 错误在全局提示
  } finally {
    switchBaselineLoading.value = false
  }
}

function openRetryModal() {
  retryGoal.value = task.value?.taskGoal || ''
  retryReason.value = ''
  retryModalVisible.value = true
}

async function handleConfirmRetry() {
  if (!retryGoal.value || !retryGoal.value.trim()) {
    message.warning('任务目标不能为空')
    return
  }
  const cleanReason = retryReason.value?.trim()
  if (!cleanReason) {
    message.warning('请填写重试规划的处置原因')
    return
  }
  retryLoading.value = true
  try {
    const cleanGoal = retryGoal.value.trim()
    const response = await manualAction(taskId, 'RETRY_PLANNING', cleanReason, cleanGoal)
    retryModalVisible.value = false
    retryReason.value = ''
    await fetchAll()
    if (response.data.status === 'PENDING_MANUAL') {
      message.warning(response.data.failureReason || '重试规划未通过校验，任务仍待人工处理')
    } else {
      message.success('重试规划已提交')
    }
  } catch (err) {
    // 错误在全局提示
  } finally {
    retryLoading.value = false
  }
}

const markFailedVisible = ref(false)
const markFailedReason = ref('')

async function handleMarkFailed() {
  const cleanReason = markFailedReason.value?.trim()
  if (!cleanReason) {
    message.warning('请填写置为失败的原因')
    return
  }
  await handleManualAction('MARK_FAILED', cleanReason)
  markFailedVisible.value = false
  markFailedReason.value = ''
}

async function handleManualAction(action, reason) {
  if (action === 'RETRY_PLANNING') {
    openRetryModal()
    return
  }
  if (action === 'SWITCH_TO_BASELINE' && !reason) {
    openSwitchBaselineModal()
    return
  }
  if (action === 'MARK_FAILED' && !reason) {
    markFailedVisible.value = true
    return
  }
  const response = await manualAction(taskId, action, reason)
  await fetchAll()
  if (response.data.status === 'PENDING_MANUAL') {
    message.warning(response.data.failureReason || '处置未通过校验，任务仍待人工处理')
  } else {
    message.success('操作已提交')
  }
}

async function handleClarify() {
  const questions = task.value?.missingInfoQuestions || []
  if (questions.some(question => !clarificationAnswers.value[question]?.trim())) {
    message.warning('请逐条回答待补充问题')
    return
  }
  clarifying.value = true
  try {
    await clarifyTask(taskId, Object.fromEntries(questions.map(question => [question, clarificationAnswers.value[question].trim()])))
    clarificationAnswers.value = {}
    await fetchAll()
    message.success(task.value?.missingInfoQuestions?.length ? '补充已保存，请继续回答新问题' : '补充已保存')
  } finally {
    clarifying.value = false
  }
}

const templateModalVisible = ref(false)
const templateModalTarget = ref(null)
const templateModalLoading = ref(false)

async function openBaselineTemplateModal(templateId) {
  if (!templateId) return
  if (templates.value[templateId]) {
    templateModalTarget.value = templates.value[templateId]
    templateModalVisible.value = true
    return
  }
  templateModalLoading.value = true
  templateModalVisible.value = true
  try {
    const resp = await getBaselineTemplate(templateId)
    templateModalTarget.value = resp.data
  } catch (err) {
    message.error('获取基线模板详情失败')
  } finally {
    templateModalLoading.value = false
  }
}

function formatVersion(v) {
  if (!v) return '—'
  return String(v).startsWith('V') ? String(v) : 'V' + v
}

async function handleTerminate() {
  const cleanReason = terminateReason.value ? terminateReason.value.trim() : ''
  if (!confirmed.value || !cleanReason) {
    message.warning('请填写终止原因并勾选二次确认')
    return
  }
  await terminateTask(taskId, cleanReason)
  message.success('任务已终止')
  terminateVisible.value = false
  fetchAll()
}

/** 对应5.5.5业务规则9：执行中任务详情刷新周期不超过15秒 */
onMounted(() => {
  unmounted = false
  stopPoll()
  fetchAll().catch(() => {})
  pollTimer = setInterval(async () => {
    if (unmounted || polling) return
    if (task.value && TERMINABLE_STATUSES.includes(task.value.status)) {
      polling = true
      try {
        await fetchAll()
      } catch {
        // 错误提示已在 fetchAll 或拦截器处理，401/403 已在 fetchAll 中停止轮询
      } finally {
        polling = false
      }
    }
  }, 10000)
})
onUnmounted(() => {
  unmounted = true
  stopPoll()
})
</script>

<style scoped>
.step-seq-cell {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}
.step-seq-highlighted {
  font-weight: 600;
  color: #cf1322;
}
:deep(.step-row-highlighted > td) {
  background-color: #fff2e8 !important;
  transition: background-color 0.25s ease;
}
:deep(.step-row-highlighted:hover > td) {
  background-color: #ffd8bf !important;
}
:deep(.step-row-highlighted > td:first-child) {
  box-shadow: inset 4px 0 0 #ff4d4f;
}
:deep(.step-row-abnormal > td) {
  background-color: #fff1f0;
}
:deep(.step-row-abnormal > td:first-child) {
  box-shadow: inset 3px 0 0 #ffa39e;
}
</style>
