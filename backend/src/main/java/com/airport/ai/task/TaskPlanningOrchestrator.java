package com.airport.ai.task;

import com.airport.ai.baseline.BaselineTemplate;
import com.airport.ai.baseline.BaselineTemplateService;
import com.airport.ai.event.TaskEventService;
import com.airport.ai.planning.PlanningModelService;
import com.airport.ai.planning.PlanningRequest;
import com.airport.ai.planning.PlanningResponse;
import com.airport.ai.risk.RiskAssessmentResult;
import com.airport.ai.risk.RiskAssessmentService;
import com.airport.ai.taskdef.TaskDefinition;
import com.airport.ai.taskdef.TaskDefinitionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 对应5.4.2~5.4.6，串联规划上下文构建、候选计划生成、三类校验、监督判定、基线降级。
 * 由TaskService在目标理解完成（infoComplete=true）后调用advance()触发，同步执行到底，
 * 不引入消息队列或异步任务（与BaselineDryRunService的同步执行风格一致）。
 * 任一环节异常均归口到PENDING_MANUAL或保持原状态，不下发任何设备指令（业务规则贯穿要求）。
 */
@Service
public class TaskPlanningOrchestrator {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(TaskPlanningOrchestrator.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_STEPS = 5;
    private static final String GENERAL_SERVICE_FAMILY = "GENERAL_SERVICE";
    private static final java.util.Set<String> RETRYABLE_GENERAL_PLAN_ERRORS = java.util.Set.of(
            "ERR_STEP_LIMIT_EXCEEDED",
            "ERR_STEP_FIELD_MISSING",
            "ERR_STEP_DUPLICATE_SEQ",
            "ERR_STEP_DEPENDENCY_ORDER",
            "ERR_STEP_LOOP_DETECTED",
            "ERR_CAPABILITY_PARAMETER_INVALID",
            "ERR_CAPABILITY_NOT_IN_TASK_DEFINITION",
            "ERR_LOCATION_OUT_OF_MAP",
            "ERR_CROSS_ZONE_FIXED_DEVICE",
            "ERR_MAX_DISTANCE_EXCEEDED",
            "ERR_MOTION_SAFETY_FIELD",
            "ERR_TASK_DEFINITION_CONSTRAINT"
    );

    private final TaskMapper taskMapper;
    private final PlanVersionMapper planVersionMapper;
    private final ContextSnapshotService contextSnapshotService;
    private final PlanValidationService planValidationService;
    private final PlanningModelService planningModelService;
    private final RiskAssessmentService riskAssessmentService;
    private final BaselineTemplateService baselineTemplateService;
    private final TaskEventService taskEventService;
    private final TaskExecutionOrchestrator taskExecutionOrchestrator;
    private final TaskDefinitionService taskDefinitionService;
    private final TaskExceptionMapper taskExceptionMapper;
    @Autowired(required = false)
    private com.airport.ai.planning.PlanningModelCallLogService planningModelCallLogService;

    @Autowired
    public TaskPlanningOrchestrator(TaskMapper taskMapper,
                                     PlanVersionMapper planVersionMapper,
                                     ContextSnapshotService contextSnapshotService,
                                     PlanValidationService planValidationService,
                                     PlanningModelService planningModelService,
                                     RiskAssessmentService riskAssessmentService,
                                     BaselineTemplateService baselineTemplateService,
                                     TaskEventService taskEventService,
                                     TaskExecutionOrchestrator taskExecutionOrchestrator,
                                     TaskDefinitionService taskDefinitionService,
                                     @Lazy TaskExceptionMapper taskExceptionMapper) {
        this.taskMapper = taskMapper;
        this.planVersionMapper = planVersionMapper;
        this.contextSnapshotService = contextSnapshotService;
        this.planValidationService = planValidationService;
        this.planningModelService = planningModelService;
        this.riskAssessmentService = riskAssessmentService;
        this.baselineTemplateService = baselineTemplateService;
        this.taskEventService = taskEventService;
        this.taskExecutionOrchestrator = taskExecutionOrchestrator;
        this.taskDefinitionService = taskDefinitionService;
        this.taskExceptionMapper = taskExceptionMapper;
    }

    public TaskPlanningOrchestrator(TaskMapper taskMapper,
                                     PlanVersionMapper planVersionMapper,
                                     ContextSnapshotService contextSnapshotService,
                                     PlanValidationService planValidationService,
                                     PlanningModelService planningModelService,
                                     RiskAssessmentService riskAssessmentService,
                                     BaselineTemplateService baselineTemplateService,
                                     TaskEventService taskEventService,
                                     TaskExecutionOrchestrator taskExecutionOrchestrator,
                                     TaskDefinitionService taskDefinitionService) {
        this(taskMapper, planVersionMapper, contextSnapshotService, planValidationService,
             planningModelService, riskAssessmentService, baselineTemplateService,
             taskEventService, taskExecutionOrchestrator, taskDefinitionService, null);
    }

    /**
     * 目标理解完成后的推进入口，对应基本路径：5.4.2构建上下文 -&gt; 5.4.3候选计划生成 -&gt;
     * 5.4.4三类校验 -&gt; 5.4.5监督判定 -&gt; 低风险进PENDING_ASSIGNMENT / 高风险进5.4.6降级。
     */
    @Transactional
    public void advance(Long taskId) {
        Task task = taskMapper.findById(taskId).orElseThrow();
        if (task.getStatus() != TaskStatus.PLANNING) {
            return; // 已推进过或已终止，避免重复触发（如clarify多次补充但均已完整的边界情况）
        }
        try {
            doAdvance(task);
        } catch (RuntimeException e) {
            LOG.error("Planning advance failed for task {}", taskId, e);
            // 兜底：任何未预期异常（JSON解析失败、空指针等）都不得向上传播——本方法由TaskService.submit/
            // clarify在同一事务内调用，未捕获的非BusinessException会导致刚创建的任务记录一并回滚，
            // 与"生成任务实例是强制后置条件"矛盾。统一归口待人工处理，不下发任何设备指令。
            taskEventService.append(taskId, "PLAN_GENERATED", "SYSTEM", "ERR_PLANNING_UNEXPECTED",
                    "规划链路执行异常: " + e.getMessage());
            toPendingManual(task, "规划链路执行异常: " + e.getMessage());
        }
    }

    /** Explicit manual choice skips the autonomous model and uses the same validated downgrade gate. */
    @Transactional
    public void switchToBaseline(Long taskId) {
        Task task = taskMapper.findById(taskId).orElseThrow();
        if (task.getStatus() != TaskStatus.PLANNING) return;
        try {
            downgradeOrManual(task, "运行操作员选择基线模板");
        } catch (RuntimeException ex) {
            taskEventService.append(taskId, "BASELINE_DOWNGRADED", "SYSTEM", "ERR_TEMPLATE_VALIDATION_FAILED",
                    "人工切换基线失败: " + ex.getMessage());
            toPendingManual(task, "人工切换基线失败: " + ex.getMessage());
        }
    }
    /** 目标理解超时/异常后的归口（DEF-S3-033）：与人工切换基线共用已校验的降级闸门，不可用转待人工。 */
    @Transactional
    public void downgradeAfterUnderstandingFailure(Long taskId, String reason) {
        Task task = taskMapper.findById(taskId).orElseThrow();
        if (task.getStatus() != TaskStatus.PLANNING) return;
        try {
            downgradeOrManual(task, reason);
        } catch (RuntimeException ex) {
            taskEventService.append(taskId, "BASELINE_DOWNGRADED", "SYSTEM", "ERR_TEMPLATE_VALIDATION_FAILED",
                    "目标理解失败后基线降级异常: " + ex.getMessage());
            toPendingManual(task, reason + "；基线降级异常: " + ex.getMessage());
        }
    }

    private void doAdvance(Task task) {
        Long taskId = task.getId();
        List<String> requiredCapabilities = extractRequiredCapabilities(task);

        // 5.4.2 规划上下文构建
        ContextSnapshot snapshot = contextSnapshotService.buildSnapshot(taskId, requiredCapabilities);
        taskEventService.append(taskId, "CONTEXT_SNAPSHOT_GENERATED", "SYSTEM", null,
                "生成规划上下文快照" + snapshot.getSnapshotCode());

        Map<String, Object> coverage = parseMap(snapshot.getCapabilityCoverage());
        List<String> missingCapabilities = (List<String>) coverage.getOrDefault("missing", List.of());
        if (!requiredCapabilities.isEmpty() && missingCapabilities.size() == requiredCapabilities.size()) {
            // 业务规则7：任务族所需能力类型完全缺失时，直接生成能力缺口异常，不再调用规划模型
            taskEventService.append(taskId, "PLAN_GENERATED", "SYSTEM", "ERR_CAPABILITY_GAP_ALL_MISSING",
                    "任务族所需能力类型完全缺失: " + missingCapabilities);
            downgradeOrManual(task, "能力缺口: 任务族所需能力类型" + missingCapabilities + "完全缺失");
            return;
        }

        // 5.4.3 候选计划生成（GENERAL_SERVICE 无基线模板，对可纠偏的格式/步骤数/参数校验失败允许至多 1 次受控重试，仍严格执行三类硬校验）
        List<Map<String, Object>> snapshotAgents = contextSnapshotService.parseAgents(snapshot.getAgents());
        List<String> allowedCapabilityTypes = allowedCapabilityTypes(task.getTaskFamily());
        String expectedCompletionCondition = resolveExpectedCompletionCondition(task);
        boolean allowGeneralRetry = GENERAL_SERVICE_FAMILY.equals(task.getTaskFamily());

        Long[] planCallLogIdHolder = new Long[1];
        PlanningResponse planningResponse = callPlanningModel(task, snapshot, requiredCapabilities, planCallLogIdHolder, null);
        if (planningResponse == null) {
            // 模型服务不可用/超时/结构无法解析，转基线模板降级或待人工，不下发设备指令
            downgradeOrManual(task, "候选计划生成失败或模型服务不可用");
            return;
        }

        List<Map<String, Object>> steps = planningResponse.getPlanSteps();
        PlanValidationResult validation = null;
        if (steps == null || PlanStepRules.executableCount(steps) > MAX_STEPS) {
            String feedback = "可执行步骤数为" + PlanStepRules.executableCount(steps) + "，超过上限5或为空，请精简为1~5步最小必要方案";
            if (allowGeneralRetry) {
                taskEventService.append(taskId, "PLAN_GENERATED", "SYSTEM", "GENERAL_SERVICE_PLAN_RETRY",
                        "通用任务首次候选计划步骤数超限或为空，触发1次受控纠偏重试: " + feedback);
                PlanningResponse retried = callPlanningModel(task, snapshot, requiredCapabilities, planCallLogIdHolder, feedback);
                if (retried != null) {
                    planningResponse = retried;
                    steps = retried.getPlanSteps();
                }
            }
            if (steps == null || PlanStepRules.executableCount(steps) > MAX_STEPS) {
                // 备选路径2a：模型返回可执行步骤数超过5（条件节点不计、分支动作计数），直接判定结构校验失败，不做自动截断
                com.airport.ai.event.TaskEvent limitEv = taskEventService.append(taskId, "PLAN_VALIDATED", "SYSTEM", "ERR_STEP_LIMIT_EXCEEDED",
                        "候选计划可执行步骤数" + PlanStepRules.executableCount(steps) + "超过上限5或为空");
                bindModelCallEvent(planCallLogIdHolder[0], limitEv);
                downgradeOrManual(task, "候选计划结构校验失败：步骤数超过5或响应为空");
                return;
            }
        }

        // 5.4.4 计划三类校验，约束校验维度接入5.6.1任务定义声明的可用能力类型范围
        validation = validateCandidatePlan(steps, snapshotAgents, allowedCapabilityTypes, task.getTaskFamily(), taskId, expectedCompletionCondition);
        if (!validation.isAllPassed() && allowGeneralRetry && isRetryableGeneralValidation(validation)) {
            String feedback = buildValidationFeedback(validation);
            taskEventService.append(taskId, "PLAN_GENERATED", "SYSTEM", "GENERAL_SERVICE_PLAN_RETRY",
                    "通用任务首次候选计划未通过校验，触发1次受控纠偏重试: " + feedback);
            PlanningResponse retried = callPlanningModel(task, snapshot, requiredCapabilities, planCallLogIdHolder, feedback);
            if (retried != null) {
                List<Map<String, Object>> retriedSteps = retried.getPlanSteps();
                if (retriedSteps != null && PlanStepRules.executableCount(retriedSteps) <= MAX_STEPS) {
                    planningResponse = retried;
                    steps = retriedSteps;
                    validation = validateCandidatePlan(steps, snapshotAgents, allowedCapabilityTypes, task.getTaskFamily(), taskId, expectedCompletionCondition);
                } else {
                    com.airport.ai.event.TaskEvent limitEv = taskEventService.append(taskId, "PLAN_VALIDATED", "SYSTEM", "ERR_STEP_LIMIT_EXCEEDED",
                            "候选计划纠偏重试后可执行步骤数" + PlanStepRules.executableCount(retriedSteps) + "仍超过上限5或为空");
                    bindModelCallEvent(planCallLogIdHolder[0], limitEv);
                    downgradeOrManual(task, "候选计划结构校验失败：步骤数超过5或响应为空");
                    return;
                }
            }
        }

        PlanVersion planVersion = new PlanVersion();
        planVersion.setTaskId(taskId);
        planVersion.setVersionNo((int) (planVersionMapper.countByTaskId(taskId) + 1));
        planVersion.setSource("AUTONOMOUS");
        planVersion.setSnapshotId(snapshot.getSnapshotCode());
        // 校验通过的版本只保存可执行步骤（条件节点折叠进分支动作）；未通过的保留模型原始返回供错误清单核对
        planVersion.setPlanSteps(toJson(validation.isAllPassed() ? PlanStepRules.foldConditionNodes(steps) : steps));
        planVersion.setConfidence(planningResponse.getConfidence());
        planVersionMapper.insert(planVersion);
        task.setCurrentPlanVersionId(planVersion.getId());
        taskMapper.update(task);
        com.airport.ai.event.TaskEvent planGenEv = taskEventService.append(taskId, "PLAN_GENERATED", "SYSTEM", null,
                "候选计划生成完成，来源AUTONOMOUS，版本" + planVersion.getVersionNo());
        bindModelCallEvent(planCallLogIdHolder[0], planGenEv);
        applyValidationResult(planVersion, validation);

        if (!validation.isAllPassed()) {
            String primaryReason = validation.getErrors().isEmpty() ? "ERR_VALIDATION_FAILED" : validation.getErrors().get(0).getReasonCode();
            StringBuilder summary = new StringBuilder("候选计划三类校验未通过: ");
            summary.append(validation.getErrors().size()).append("项错误");
            if (!validation.getErrors().isEmpty()) {
                summary.append(" [");
                for (int i = 0; i < validation.getErrors().size(); i++) {
                    var err = validation.getErrors().get(i);
                    if (i > 0) summary.append("; ");
                    summary.append(err.getErrorType()).append(" 步骤").append(err.getStepSeq() == null ? "-" : err.getStepSeq())
                           .append(": ").append(err.getDescription()).append("(").append(err.getReasonCode()).append(")");
                }
                summary.append("]");
            }
            taskEventService.append(taskId, "PLAN_VALIDATED", "SYSTEM", primaryReason, summary.toString());
            // DEF-S3-123: 记录可追溯的能力缺口异常（如CAP_BAGGAGE_MEASURE无在线设备）
            if (taskExceptionMapper != null) {
                for (var err : validation.getErrors()) {
                    if ("CAPABILITY".equalsIgnoreCase(err.getErrorType()) || "ERR_NO_ONLINE_CANDIDATE".equals(err.getReasonCode())) {
                        TaskException ex = new TaskException();
                        ex.setTaskId(taskId);
                        ex.setStepSeq(err.getStepSeq() != null ? err.getStepSeq() : 1);
                        ex.setExceptionType("CAPABILITY_GAP");
                        ex.setReasonCode(err.getReasonCode() != null ? err.getReasonCode() : "ERR_NO_CANDIDATE_AVAILABLE");
                        ex.setExceptionStatus("PROCESSING");
                        ex.setOccurredAt(LocalDateTime.now());
                        ex.setRecoveryAction("无可用候选设备，恢复动作未执行");
                        ex.setRecoveryResult("FAILED");
                        ex.setImpactConclusion("规划三类校验发现能力缺口: " + err.getDescription());
                        taskExceptionMapper.insert(ex);
                    }
                }
            }
            downgradeOrManual(task, "候选计划三类校验未通过，转基线模板降级: " + primaryReason);
            return;
        }

        planVersion.setFrozenAt(LocalDateTime.now());
        planVersionMapper.update(planVersion);
        taskEventService.append(taskId, "PLAN_VALIDATED", "SYSTEM", null, "候选计划三类校验全部通过，已冻结版本");

        task.setStatus(TaskStatus.SUPERVISING);
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.update(task);

        // 5.4.5 监督智能体风险判定
        judgeAndRoute(task, planVersion, snapshot, planningResponse);
    }

    /**
     * 对应5.4.5：低风险自动进待分配；高风险自动进基线降级；无法确定/服务不可用进待人工处理。
     */
    private void judgeAndRoute(Task task, PlanVersion planVersion, ContextSnapshot snapshot,
                                PlanningResponse planningResponse) {
        int minCandidateCount = minCandidateCount(planVersion, snapshot, task.getTaskFamily());
        RiskAssessmentResult riskResult;
        try {
            riskResult = riskAssessmentService.assess(planVersion, task.getTaskFamily(), snapshot.getGeneratedAt(),
                    Boolean.TRUE.equals(planningResponse.getCandidateDiverse()), minCandidateCount);
        } catch (Exception e) {
            // 异常路径4b：监督服务不可用或判定超时，进入待人工处理，不下发设备指令
            taskEventService.append(task.getId(), "SUPERVISION_JUDGED", "SYSTEM", "ERR_SUPERVISION_UNAVAILABLE",
                    "监督服务不可用或判定异常: " + e.getMessage());
            toPendingManual(task, "监督服务不可用或判定异常: " + e.getMessage());
            return;
        }

        planVersion.setRiskLevel(riskResult.getRiskLevel());
        planVersion.setRiskReasonCode(riskResult.getRiskReasonCode());
        planVersion.setJudgmentBasis(riskResult.getJudgmentBasis());
        planVersion.setRuleSetVersion(riskResult.getRuleSetVersion());
        planVersionMapper.update(planVersion);

        // SRS_F014.R10：判定结果、原因码、判定依据、置信度、所用规则集版本和处置策略写入任务事件时间线
        taskEventService.append(task.getId(), "SUPERVISION_JUDGED", "SYSTEM", riskResult.getRiskReasonCode(),
                riskResult.timelineDetail("监督判定"));

        switch (riskResult.getRiskLevel()) {
            case "LOW" -> {
                task.setStatus(TaskStatus.PENDING_ASSIGNMENT);
                task.setUpdatedAt(LocalDateTime.now());
                taskMapper.update(task);
                // 对应5.5.1前置条件：低风险计划冻结后立即启动执行监督链路，开始设备分配
                taskExecutionOrchestrator.startExecution(task.getId(), planVersion.getId());
            }
            case "HIGH" -> downgradeOrManual(task, "监督判定高风险: " + riskResult.getRiskReasonCode());
            default -> toPendingManual(task, "监督智能体输出无法确定");
        }
    }

    /** 单次任务申请资源时的最小可用候选设备数量，跨全部步骤取最小值（对应RULE_RESOURCE_CRITICAL） */
    @SuppressWarnings("unchecked")
    private int minCandidateCount(PlanVersion planVersion, ContextSnapshot snapshot, String taskFamily) {
        List<Map<String, Object>> steps = parseSteps(planVersion.getPlanSteps());
        int min = Integer.MAX_VALUE;
        for (Map<String, Object> step : steps) {
            if (PlanStepRules.isConditionNode(step)) continue;
            String capabilityType = String.valueOf(step.get("capabilityType"));
            int count = contextSnapshotService.countAvailableCandidates(snapshot, capabilityType, taskFamily);
            min = Math.min(min, count);
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    /**
     * 对应5.4.6：自动选择满足任务目标、能力和五步限制的已启用基线模板，模板仍须通过三类校验；
     * 无匹配模板或模板校验失败时才进入待人工处理。
     */
    private void downgradeOrManual(Task task, String downgradeReason) {
        Long taskId = task.getId();
        String taskFamily = task.getTaskFamily();
        Optional<BaselineTemplate> matched = taskFamily == null ? Optional.empty()
                : baselineTemplateService.matchForDowngrade(taskFamily);

        if (matched.isEmpty()) {
            taskEventService.append(taskId, "BASELINE_DOWNGRADED", "SYSTEM", "ERR_NO_BASELINE_TEMPLATE",
                    "无匹配的已启用基线模板: " + downgradeReason);
            toPendingManual(task, downgradeReason + "；且无匹配的已启用基线模板");
            return;
        }

        BaselineTemplate template = matched.get();
        // Bind typed template defaults before real execution while retaining original scene context.
        Map<String, Object> scene;
        try {
            scene = task.getSceneParams()==null ? new java.util.LinkedHashMap<>()
                    : new java.util.LinkedHashMap<>(MAPPER.readValue(task.getSceneParams(),Map.class));
            Map<String,Object> parsedGoal = task.getGoalParsingResult()==null ? Map.of()
                    : MAPPER.readValue(task.getGoalParsingResult(),Map.class);
            // 显式场景参数 > 目标理解解析值 > 模板默认值（DEF-S3-085）
            TemplateInputBinder.Result bound = TemplateInputBinder.bindScenario(template, task.getTaskFamily(), scene, parsedGoal);
            if (TemplateInputBinder.hasUnresolvedGoalLocation(task.getTaskGoal(), parsedGoal,
                    bound.defaultedLocations(), bound.values())) {
                taskEventService.append(taskId, "BASELINE_INPUT_DEFAULTED", "SYSTEM", "ERR_LOCATION_UNRESOLVED",
                        "原任务目标要求特定地点但目标理解未给出可用目的地且无显式场景参数，拒绝以模板默认地点执行: "
                                + bound.defaultedLocations());
                toPendingManual(task, downgradeReason + "；原目标要求地点但未解析出可用目的地且无显式场景参数，需人工确认目标地点: "
                        + bound.defaultedLocations());
                return;
            }
            scene.putAll(bound.values());
            task.setSceneParams(toJson(scene)); taskMapper.update(task);
            if (!bound.fromParsedGoal().isEmpty()) {
                taskEventService.append(taskId, "BASELINE_INPUT_BOUND", "SYSTEM", null,
                        "基线模板输入取自目标理解解析结果: " + bound.fromParsedGoal());
            }
            if (!bound.defaultedLocations().isEmpty()) {
                // 没有显式值也没有解析值，且原目标未指向其他地点，留下可追溯记录
                taskEventService.append(taskId, "BASELINE_INPUT_DEFAULTED", "SYSTEM", "WARN_LOCATION_DEFAULTED",
                        "任务未提供也未能解析以下地点，使用了模板默认值: " + bound.defaultedLocations());
            }
        } catch (Exception ex) {
            toPendingManual(task,"基线模板输入无法绑定: " + ex.getMessage()); return;
        }
        List<Map<String, Object>> templateSteps = normalizeTemplateSteps(parseSteps(template.getSteps()));
        bindTemplateParamMapping(templateSteps, scene);

        // 重新构建上下文快照供模板校验使用（模板步骤同样需要能力/在线候选校验）
        List<String> requiredCapabilities = templateSteps.stream()
                .map(s -> String.valueOf(s.get("capabilityType"))).distinct().toList();
        ContextSnapshot snapshot = contextSnapshotService.buildSnapshot(taskId, requiredCapabilities);
        List<Map<String, Object>> snapshotAgents = contextSnapshotService.parseAgents(snapshot.getAgents());

        String expectedCompletionCondition = resolveExpectedCompletionCondition(task);
        PlanValidationResult validation = expectedCompletionCondition != null
                ? planValidationService.validate(templateSteps, snapshotAgents, null, task.getTaskFamily(), 0, taskId, expectedCompletionCondition)
                : planValidationService.validate(templateSteps, snapshotAgents, null, task.getTaskFamily());
        planValidationService.requireCoreScenarioCoverage(templateSteps, task.getTaskFamily(), validation);

        PlanVersion downgradedVersion = new PlanVersion();
        downgradedVersion.setTaskId(taskId);
        downgradedVersion.setVersionNo((int) (planVersionMapper.countByTaskId(taskId) + 1));
        downgradedVersion.setSource("BASELINE_TEMPLATE");
        downgradedVersion.setBaselineTemplateId(template.getId());
        downgradedVersion.setRuleSetVersion(template.getTemplateVersion());
        downgradedVersion.setSnapshotId(snapshot.getSnapshotCode());
        downgradedVersion.setPlanSteps(toJson(templateSteps));
        applyValidationResult(downgradedVersion, validation);

        if (!validation.isAllPassed()) {
            planVersionMapper.insert(downgradedVersion);
            String primaryReason = validation.getErrors().isEmpty() ? "ERR_TEMPLATE_VALIDATION_FAILED" : validation.getErrors().get(0).getReasonCode();
            StringBuilder summary = new StringBuilder("所选基线模板").append(template.getTemplateName()).append("三类校验未通过: ");
            summary.append(validation.getErrors().size()).append("项错误");
            if (!validation.getErrors().isEmpty()) {
                summary.append(" [");
                for (int i = 0; i < validation.getErrors().size(); i++) {
                    var err = validation.getErrors().get(i);
                    if (i > 0) summary.append("; ");
                    summary.append(err.getErrorType()).append(" 步骤").append(err.getStepSeq() == null ? "-" : err.getStepSeq())
                           .append(": ").append(err.getDescription()).append("(").append(err.getReasonCode()).append(")");
                }
                summary.append("]");
            }
            taskEventService.append(taskId, "BASELINE_DOWNGRADED", "SYSTEM", primaryReason, summary.toString());
            toPendingManual(task, downgradeReason + "；所选基线模板校验失败: " + primaryReason);
            return;
        }

        downgradedVersion.setFrozenAt(LocalDateTime.now());
        planVersionMapper.insert(downgradedVersion);

        task.setCurrentPlanVersionId(downgradedVersion.getId());
        task.setDowngradeReason(downgradeReason);
        task.setFailureReason(null);
        task.setStatus(TaskStatus.DOWNGRADING);
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.update(task);

        String matchBasis = baselineTemplateService != null ? baselineTemplateService.formatSelectionBasis(template, taskFamily) : "";
        String downgradeDetail = "已自动切换至基线模板" + template.getTemplateName() + "(" + template.getTemplateVersion() + ")，原因: " + downgradeReason;
        if (matchBasis != null && !matchBasis.isBlank()) {
            downgradeDetail += "，" + matchBasis;
        }
        taskEventService.append(taskId, "BASELINE_DOWNGRADED", "SYSTEM", null, downgradeDetail);

        // 对应5.5.1前置条件：降级执行同样立即启动执行监督链路
        taskExecutionOrchestrator.startExecution(taskId, downgradedVersion.getId());
    }

    private void toPendingManual(Task task, String reason) {
        task.setStatus(TaskStatus.PENDING_MANUAL);
        task.setFailureReason(reason);
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.update(task);
        if (taskExceptionMapper != null) {
            for (TaskException ex : taskExceptionMapper.findByTaskIdOrderByOccurredAtDesc(task.getId())) {
                if ("PROCESSING".equals(ex.getExceptionStatus())) {
                    ex.setExceptionStatus("RESOLVED");
                    ex.setRecoveryResult("FAILED");
                    ex.setResolvedAt(LocalDateTime.now());
                    ex.setResolvedBy("SYSTEM");
                    ex.setImpactConclusion("规划能力缺口无法恢复且无可用基线降级，任务转入人工处理: " + reason);
                    taskExceptionMapper.update(ex);
                }
            }
        }
        // 状态转移须在时间线可见（DEF-S3-066、F020.R01）
        taskEventService.append(task.getId(), "TASK_PENDING_MANUAL", "SYSTEM", "ERR_PLANNING_FAILED", reason);
    }

    private void applyValidationResult(PlanVersion planVersion, PlanValidationResult validation) {
        planVersion.setStructureCheckResult(validation.getStructureCheckResult());
        planVersion.setCapabilityCheckResult(validation.getCapabilityCheckResult());
        planVersion.setConstraintCheckResult(validation.getConstraintCheckResult());
        planVersion.setValidationErrors(toJson(validation.getErrors()));
        if (planVersion.getId() != null) {
            planVersionMapper.update(planVersion);
        }
    }

    private PlanValidationResult validateCandidatePlan(List<Map<String, Object>> steps,
                                                       List<Map<String, Object>> snapshotAgents,
                                                       List<String> allowedCapabilityTypes,
                                                       String taskFamily,
                                                       Long taskId,
                                                       String expectedCompletionCondition) {
        PlanValidationResult validation = expectedCompletionCondition != null
                ? planValidationService.validate(steps, snapshotAgents, allowedCapabilityTypes, taskFamily, 0, taskId, expectedCompletionCondition)
                : planValidationService.validate(steps, snapshotAgents, allowedCapabilityTypes, taskFamily);
        planValidationService.requireCoreScenarioCoverage(steps, taskFamily, validation);
        return validation;
    }

    private boolean isRetryableGeneralValidation(PlanValidationResult validation) {
        if (validation == null || validation.getErrors().isEmpty()) return false;
        for (var err : validation.getErrors()) {
            String code = err.getReasonCode();
            if (code == null || !RETRYABLE_GENERAL_PLAN_ERRORS.contains(code)) {
                return false;
            }
        }
        return true;
    }

    private String buildValidationFeedback(PlanValidationResult validation) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < validation.getErrors().size(); i++) {
            var err = validation.getErrors().get(i);
            if (i > 0) sb.append("；");
            sb.append("步骤").append(err.getStepSeq() == null ? "-" : err.getStepSeq())
              .append("[").append(err.getReasonCode()).append("]: ")
              .append(err.getDescription());
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private PlanningResponse callPlanningModel(Task task, ContextSnapshot snapshot, List<String> requiredCapabilities,
                                               Long[] callLogIdHolder, String retryFeedback) {
        PlanningRequest request = new PlanningRequest();
        request.setRequestId(UUID.randomUUID().toString());
        request.setTaskGoal(SceneParamsPrivacyGuard.sanitizeGoal(task.getTaskGoal()));
        request.setTaskFamily(task.getTaskFamily());
        Map<String, Object> sceneParams = new java.util.LinkedHashMap<>(parseMap(task.getSceneParams()));
        Map<String, Object> parsedGoal = parseMap(task.getGoalParsingResult());
        if (isBlankValue(sceneParams.get("origin")) && !isBlankValue(parsedGoal.get("origin"))) {
            sceneParams.put("origin", parsedGoal.get("origin"));
        }
        if (isBlankValue(sceneParams.get("destination")) && !isBlankValue(parsedGoal.get("destination"))) {
            sceneParams.put("destination", parsedGoal.get("destination"));
        }
        if ("OVERSIZE_BAGGAGE_HANDLING".equals(task.getTaskFamily())) {
            // 业务约定：超规行李场景默认旅客就在行李所在测量点
            Object origin = sceneParams.get("origin");
            if (isBlankValue(sceneParams.get("baggageLocation")) && !isBlankValue(origin)) {
                sceneParams.put("baggageLocation", origin);
            }
            if (isBlankValue(sceneParams.get("passengerLocation"))) {
                Object paxLoc = !isBlankValue(sceneParams.get("baggageLocation")) ? sceneParams.get("baggageLocation") : origin;
                if (!isBlankValue(paxLoc)) {
                    sceneParams.put("passengerLocation", paxLoc);
                }
            }
        } else if ("SPECIAL_PASSENGER_SERVICE".equals(task.getTaskFamily())
                && isBlankValue(sceneParams.get("assistanceType"))) {
            sceneParams.put("assistanceType", inferAssistanceType(task.getTaskGoal()));
        }
        request.setSceneParams(SceneParamsPrivacyGuard.sanitize(sceneParams));

        List<String> constraints = new ArrayList<>();
        constraints.add("不得下发运动安全控制指令");
        constraints.add("步骤数不超过5");
        String definitionConstraint = resolveConstraintDescription(task);
        if (definitionConstraint != null && !definitionConstraint.isBlank()) {
            constraints.add(definitionConstraint);
        }
        if (retryFeedback != null && !retryFeedback.isBlank()) {
            constraints.add("纠偏重试（上次候选计划未通过校验，请严格修正以下问题后重新生成，严禁新增未声明参数或超出5步上限）：" + retryFeedback);
        }
        request.setConstraints(constraints.stream().distinct().toList());

        request.setCapabilityContext(contextSnapshotService.capabilityContext(snapshot, requiredCapabilities));
        request.setRemainingStepQuota(MAX_STEPS);
        request.setCompletedSteps(List.of());

        PlanningResponse response = null;
        Throwable callException = null;
        long callStarted = System.nanoTime();
        Long callLogId = null;
        try (com.airport.ai.planning.PlanningModelCallContext.Scope scope = com.airport.ai.planning.PlanningModelCallContext.open()) {
            try {
                response = planningModelService.generatePlan(request);
            } catch (RuntimeException ex) {
                callException = ex;
            }
            if (planningModelCallLogService != null) {
                callLogId = planningModelCallLogService.recordPlanning(
                        task.getId(), task.getTaskCode(), com.airport.ai.planning.PlanningModelCallLog.CALL_TYPE_PLAN_GENERATION,
                        request, response, callException, scope.draft(), (System.nanoTime() - callStarted) / 1_000_000);
            }
        }
        if (callLogIdHolder != null && callLogIdHolder.length > 0) {
            callLogIdHolder[0] = callLogId;
        }
        if (callException != null) {
            com.airport.ai.event.TaskEvent failEv = taskEventService.append(task.getId(), "PLAN_GENERATED", "SYSTEM", "ERR_PLANNING_MODEL_FAILED",
                    "候选计划生成调用异常: " + callException.getMessage());
            bindModelCallEvent(callLogId, failEv);
            return null;
        }
        if (response == null || !response.isSuccess()) {
            String errorMessage = response == null ? "响应为空" : response.getErrorMessage();
            com.airport.ai.event.TaskEvent failEv = taskEventService.append(task.getId(), "PLAN_GENERATED", "SYSTEM", "ERR_PLANNING_MODEL_FAILED",
                    "候选计划生成调用失败: " + errorMessage);
            bindModelCallEvent(callLogId, failEv);
            return null;
        }
        return response;
    }

    private void bindModelCallEvent(Long callLogId, com.airport.ai.event.TaskEvent event) {
        if (planningModelCallLogService != null && callLogId != null && event != null && event.getId() != null) {
            planningModelCallLogService.bindTaskEvent(callLogId, event.getId());
        }
    }

    /**
     * 基线模板步骤（5.3.1定义：capabilityType/paramMapping/stepTimeout/completionCondition）
     * 与自主规划步骤（5.4.3业务规则4：stepGoal/capabilityType/inputParams/precondition/
     * completionCondition/failureHandling六要素）字段结构不同——基线模板本身没有stepGoal/
     * precondition/failureHandling字段。PlanValidationService的结构校验对两种来源步骤
     * 一视同仁要求六要素齐全，若不做归一化，任何基线模板都会在此处必然结构校验失败，
     * 等于废掉"降级到基线模板"这条安全兜底路径。此处补齐缺失字段为固定业务语义占位值，
     * 不改变步骤实际执行内容（paramMapping/completionCondition等原样保留）。
     */
    private List<Map<String, Object>> normalizeTemplateSteps(List<Map<String, Object>> templateSteps) {
        // 预置F2模板步骤无stepSeq，按模板顺序补稳定序号（从1起），否则分配表step_seq非空约束失败（DEF-S3-075）
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger();
        return templateSteps.stream().map(step -> {
            Map<String, Object> normalized = new java.util.LinkedHashMap<>(step);
            int position = seq.incrementAndGet();
            if (normalized.get("stepSeq") == null) normalized.put("stepSeq", position);
            // 仅在字段整体缺失（模板5.3.1本无这三项）时派生默认值；显式写了null/空串/空白的视为模板内容缺失，
            // 保持原值交给结构硬校验拒绝，不被默认值掩盖（SRS_F012.R04，基线模板来源）
            PlanStepRules.defaultIfAbsent(normalized, "stepGoal", "执行" + normalized.get("capabilityType") + "能力（基线模板步骤）");
            PlanStepRules.defaultIfAbsent(normalized, "precondition", "候选设备在线且空闲");
            PlanStepRules.defaultIfAbsent(normalized, "failureHandling", "重试一次或转人工处理");
            // 六项字段完整性是结构硬校验（SRS_F012.R04）：无参数映射的基线步骤也要有inputParams（空对象）
            PlanStepRules.defaultIfAbsent(normalized, "inputParams", Map.of());
            return normalized;
        }).toList();
    }

    private void bindTemplateParamMapping(List<Map<String, Object>> steps, Map<String, Object> scene) {
        if (steps == null || scene == null) return;
        for (Map<String, Object> step : steps) {
            Object mappingObj = step.get("paramMapping");
            if (mappingObj instanceof List<?> mappings) {
                Object inputParamsObj = step.get("inputParams");
                Map<String, Object> inputParams = inputParamsObj instanceof Map<?, ?> m
                        ? new java.util.LinkedHashMap<>((Map<String, Object>) m)
                        : new java.util.LinkedHashMap<>();
                for (Object item : mappings) {
                    if (item instanceof Map<?, ?> map) {
                        String source = String.valueOf(map.get("source"));
                        String target = String.valueOf(map.get("target"));
                        if (source.startsWith("TEMPLATE_INPUT.")) {
                            String key = source.substring("TEMPLATE_INPUT.".length());
                            if (scene.containsKey(key)) {
                                inputParams.put(target, scene.get(key));
                            }
                        }
                    }
                }
                step.put("inputParams", inputParams);
            }
        }
    }

    /**
     * 任务族所需能力类型清单：优先取5.6.1任务定义声明的可用能力类型（权威来源），
     * 任务族未关联任务定义（如历史数据或纯基线模板任务族）时兜底取基线模板步骤能力集合。
     */
    private List<String> extractRequiredCapabilities(Task task) {
        if (task.getTaskFamily() == null) {
            return List.of();
        }
        Optional<TaskDefinition> definition = taskDefinitionService.findByCode(task.getTaskFamily());
        if (definition.isPresent()) {
            return parseCapabilityTypesJson(definition.get().getAvailableCapabilityTypes());
        }
        return baselineTemplateService.listAll().stream()
                .filter(t -> task.getTaskFamily().equals(t.getTaskFamily()))
                .flatMap(t -> parseSteps(t.getSteps()).stream())
                .map(s -> String.valueOf(s.get("capabilityType")))
                .filter(c -> c != null && !"null".equals(c))
                .distinct()
                .toList();
    }

    /** 供5.4.4约束校验使用：任务族无关联任务定义时不做能力范围约束（返回null） */
    private List<String> allowedCapabilityTypes(String taskFamily) {
        if (taskFamily == null) return null;
        return taskDefinitionService.findByCode(taskFamily)
                .map(d -> parseCapabilityTypesJson(d.getAvailableCapabilityTypes()))
                .orElse(null);
    }

    @SuppressWarnings("unchecked")
    private List<String> parseCapabilityTypesJson(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return MAPPER.readValue(json, List.class);
        } catch (Exception e) {
            return List.of();
        }
    }

    private String resolveExpectedCompletionCondition(Task task) {
        if (task == null) return null;
        List<String> conditions = new ArrayList<>();
        java.util.Set<String> lockedKeys = new java.util.HashSet<>();

        // 1. 结构化任务定义硬约束（最高权威基线，已声明字段锁定，绝不接受下游覆盖与篡改，DEF-S3-094）
        if (task.getTaskFamily() != null) {
            var def = taskDefinitionService.findByCode(task.getTaskFamily());
            if (def.isPresent() && def.get().getCompletionCondition() != null && !def.get().getCompletionCondition().isBlank()) {
                String defCond = def.get().getCompletionCondition().trim();
                conditions.add(defCond);
                extractConditionKeys(defCond, lockedKeys);
            }
        }

        // 2. 目标理解结果中的完成条件（补充来源：任务定义未声明的字段予以补充；若与定义冲突以定义为准）
        if (task.getGoalParsingResult() != null && !task.getGoalParsingResult().isBlank()) {
            try {
                Map<?, ?> parsed = MAPPER.readValue(task.getGoalParsingResult(), Map.class);
                Object cond = parsed.get("completionCondition");
                if (cond != null && !String.valueOf(cond).isBlank() && !"null".equalsIgnoreCase(String.valueOf(cond))) {
                    filterAndAppendGoalCondition(String.valueOf(cond).trim(), lockedKeys, conditions);
                }
            } catch (Exception ignored) {}
        }

        // 3. 用户原始任务目标文本中若显式携带 key=val 格式断言（如 required routeGenerated=true）
        if (task.getTaskGoal() != null && !task.getTaskGoal().isBlank()) {
            extractExplicitConditionClauses(task.getTaskGoal(), lockedKeys, conditions);
        }

        if (conditions.isEmpty()) return null;
        return String.join("; ", conditions.stream().distinct().toList());
    }

    private String resolveConstraintDescription(Task task) {
        if (task == null || task.getTaskFamily() == null) return null;
        return taskDefinitionService.findByCode(task.getTaskFamily())
                .map(com.airport.ai.taskdef.TaskDefinition::getConstraintDescription)
                .filter(c -> !c.isBlank())
                .orElse(null);
    }

    private static final java.util.regex.Pattern EXPLICIT_COND_PATTERN = java.util.regex.Pattern.compile(
            "(?i)\\b([a-zA-Z][a-zA-Z0-9_]*)\\s*(?:==|=|:)\\s*(true|false|1|0)\\b");

    private void extractExplicitConditionClauses(String text, java.util.Set<String> lockedKeys, List<String> conditions) {
        if (text == null || text.isBlank()) return;
        java.util.regex.Matcher m = EXPLICIT_COND_PATTERN.matcher(text);
        while (m.find()) {
            String rawKey = m.group(1);
            String normKey = rawKey.toLowerCase().replaceAll("[_\\-\\s]", "");
            if (!lockedKeys.contains(normKey)) {
                String val = m.group(2);
                conditions.add(rawKey + "=" + val.toLowerCase());
            }
        }
    }

    private void extractConditionKeys(String conditionText, java.util.Set<String> keys) {
        if (conditionText == null || conditionText.isBlank()) return;
        String[] tokens = conditionText.split("[,;\\n]|(?i)\\s+and\\s+|&&");
        for (String token : tokens) {
            String trimmed = token.trim();
            int sepIdx = findSep(trimmed);
            if (sepIdx > 0) {
                keys.add(trimmed.substring(0, sepIdx).trim().toLowerCase().replaceAll("[_\\-\\s]", ""));
            }
        }
    }

    private void filterAndAppendGoalCondition(String goalCondition, java.util.Set<String> lockedKeys, List<String> conditions) {
        if (goalCondition == null || goalCondition.isBlank()) return;
        String[] tokens = goalCondition.split("[,;\\n]|(?i)\\s+and\\s+|&&");
        List<String> validTokens = new ArrayList<>();
        for (String token : tokens) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) continue;
            int sepIdx = findSep(trimmed);
            if (sepIdx > 0) {
                String key = trimmed.substring(0, sepIdx).trim().toLowerCase().replaceAll("[_\\-\\s]", "");
                if (!lockedKeys.contains(key)) {
                    validTokens.add(trimmed);
                }
            } else {
                validTokens.add(trimmed);
            }
        }
        if (!validTokens.isEmpty()) {
            conditions.add(String.join("; ", validTokens));
        }
    }

    private int findSep(String text) {
        if (text.contains("==")) return text.indexOf("==");
        if (text.contains("=")) return text.indexOf("=");
        if (text.contains(":")) return text.indexOf(":");
        return -1;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> parseSteps(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(json, List.class);
        } catch (Exception e) {
            throw new RuntimeException("解析失败: " + json, e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return MAPPER.readValue(json, Map.class);
        } catch (Exception e) {
            throw new RuntimeException("解析失败: " + json, e);
        }
    }

    private String inferAssistanceType(String taskGoal) {
        if (taskGoal == null) return "特殊旅客协助";
        if (taskGoal.contains("轮椅")) return "轮椅协助";
        if (taskGoal.contains("无人陪伴儿童") || taskGoal.contains("无陪儿童")) return "无人陪伴儿童";
        if (taskGoal.contains("急救") || taskGoal.contains("医疗") || taskGoal.contains("不适") || taskGoal.contains("头晕")) return "医疗协助";
        if (taskGoal.contains("视障") || taskGoal.contains("盲人")) return "视障引导";
        if (taskGoal.contains("VIP") || taskGoal.contains("行动不便")) return "行动不便协助";
        if (taskGoal.contains("老年") || taskGoal.contains("老人")) return "老年旅客协助";
        return "特殊旅客协助";
    }

    private boolean isBlankValue(Object val) {
        return val == null || String.valueOf(val).isBlank();
    }

    private String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new RuntimeException("序列化失败", e);
        }
    }
}
