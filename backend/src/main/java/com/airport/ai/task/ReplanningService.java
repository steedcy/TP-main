package com.airport.ai.task;

import com.airport.ai.baseline.BaselineTemplate;
import com.airport.ai.baseline.BaselineTemplateService;
import com.airport.ai.device.ParameterValues;
import com.airport.ai.event.TaskEventService;
import com.airport.ai.planning.PlanningModelService;
import com.airport.ai.planning.PlanningRequest;
import com.airport.ai.planning.PlanningResponse;
import com.airport.ai.risk.RiskAssessmentResult;
import com.airport.ai.risk.RiskAssessmentService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 对应5.5.4局部重新规划。每个任务最多触发一次（业务规则1，tasks.replan_used），
 * 不改变原始目标（业务规则2），保留已完成步骤结果，仅替换失败步骤及其后续步骤（业务规则3）。
 * 新版本仍受五步限制，剩余额度=5-已完成步骤数（业务规则4），复用B4~B6链路重新构建
 * 上下文、三类校验、监督判定，判高风险时仍按5.4.6自动基线降级（业务规则9）。
 */
@Service
public class ReplanningService {
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    @org.springframework.beans.factory.annotation.Autowired
    private com.airport.ai.taskdef.TaskDefinitionMapper definitions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TaskExceptionMapper taskExceptionMapper;

    public void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.transactionManager = transactionManager;
    }

    public record PlanStartInfo(Long taskId, Long planVersionId, Integer failedStepSeq) {}

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ReplanningService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_STEPS = 5;

    private final TaskMapper taskMapper;
    private final PlanVersionMapper planVersionMapper;
    private final TaskStepAssignmentMapper assignmentMapper;
    private final ContextSnapshotService contextSnapshotService;
    private final PlanValidationService planValidationService;
    private final PlanningModelService planningModelService;
    private final RiskAssessmentService riskAssessmentService;
    private final TaskExecutionOrchestrator taskExecutionOrchestrator;
    private final TaskEventService taskEventService;
    private final BaselineTemplateService baselineTemplateService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.airport.ai.planning.PlanningModelCallLogService planningModelCallLogService;

    public ReplanningService(TaskMapper taskMapper,
                              PlanVersionMapper planVersionMapper,
                              TaskStepAssignmentMapper assignmentMapper,
                              ContextSnapshotService contextSnapshotService,
                              PlanValidationService planValidationService,
                              PlanningModelService planningModelService,
                              RiskAssessmentService riskAssessmentService,
                              TaskExecutionOrchestrator taskExecutionOrchestrator,
                              TaskEventService taskEventService,
                              BaselineTemplateService baselineTemplateService) {
        this.taskMapper = taskMapper;
        this.planVersionMapper = planVersionMapper;
        this.assignmentMapper = assignmentMapper;
        this.contextSnapshotService = contextSnapshotService;
        this.planValidationService = planValidationService;
        this.planningModelService = planningModelService;
        this.riskAssessmentService = riskAssessmentService;
        this.taskExecutionOrchestrator = taskExecutionOrchestrator;
        this.taskEventService = taskEventService;
        this.baselineTemplateService = baselineTemplateService;
    }

    /**
     * @param failedStepSeq 触发重规划的失败步骤序号，其之前（不含）的COMPLETED步骤原样保留，
     *                      该步骤及其后续步骤全部替换为新计划
     * @param reason        重规划原因（异常类型+原因码），写入tasks.replanning_reason
     */
    public void replan(Long taskId, Integer failedStepSeq, String reason) {
        PlanStartInfo startInfo = executeInNewTransaction(() -> replanCore(taskId, failedStepSeq, reason));
        if (startInfo == null) {
            return;
        }

        try {
            startExecutionInTransaction(startInfo.taskId(), startInfo.planVersionId(), startInfo.failedStepSeq());
        } catch (Throwable ex) {
            log.error("Failed to start execution after replanning for task {}: {}", taskId, ex.getMessage(), ex);
            commitExecutionFailure(taskId, startInfo.failedStepSeq(), ex);
        }
    }

    private PlanStartInfo replanCore(Long taskId, Integer failedStepSeq, String reason) {
        Task task = taskMapper.findById(taskId).orElse(null);
        if (task == null) {
            log.warn("Task {} is not yet visible in REQUIRES_NEW transaction during replanning; skipping replan", taskId);
            return null;
        }
        if (Boolean.TRUE.equals(task.getReplanUsed())) {
            toPendingManual(task, failedStepSeq, "ERR_REPLAN_LIMIT_EXCEEDED", "重新规划机会已使用，不允许第二次请求");
            return null;
        }
        // 备选路径2a：剩余额度为0直接判无法重规划（异常发生步骤本身即占用了一个步骤名额，
        // 但该步骤已失败不计入"已完成"，故剩余额度=5-已完成步骤数，允许等于1时仍可重规划1个替换步骤）
        List<TaskStepAssignment> assignments = assignmentMapper.findByPlanVersionIdOrderByStepSeqAsc(task.getCurrentPlanVersionId());
        // 只有失败步骤之前、实际完成的动作占用额度；重试和失败事件本身不产生新步骤
        long completedCount = assignments.stream().filter(a -> "COMPLETED".equals(a.getStepStatus())
                && a.getStepSeq() != null && a.getStepSeq() < failedStepSeq).count();
        int remainingQuota = MAX_STEPS - (int) completedCount;
        if (remainingQuota <= 0) {
            task.setReplanUsed(true);
            task.setReplanningReason(reason);
            taskEventService.append(taskId, "REPLAN_FAILED", "SYSTEM", "ERR_STEP_QUOTA_EXHAUSTED",
                    "已完成步骤数达到5步上限，无剩余步骤额度，无法重新规划");
            toPendingManual(task, failedStepSeq, "ERR_STEP_QUOTA_EXHAUSTED", "重新规划失败：已完成步骤数达到5步上限，无剩余额度");
            return null;
        }

        PlanVersion originalVersion = planVersionMapper.findById(task.getCurrentPlanVersionId()).orElseThrow();
        List<Map<String, Object>> originalSteps = parseSteps(originalVersion.getPlanSteps());
        Map<Integer, TaskStepAssignment> completedAssignments = assignments.stream()
                .filter(a -> "COMPLETED".equals(a.getStepStatus()) && a.getStepSeq() < failedStepSeq)
                .collect(java.util.stream.Collectors.toMap(TaskStepAssignment::getStepSeq, a -> a));
        List<Map<String, Object>> completedSteps = new ArrayList<>();
        for (Map<String, Object> original : originalSteps) {
            Integer seq = asInteger(original.get("stepSeq"));
            if (seq == null || seq >= failedStepSeq) continue;
            TaskStepAssignment completed = completedAssignments.get(seq);
            if (completed == null) {
                toPendingManual(task, failedStepSeq, "ERR_PREVIOUS_STEPS_INCOMPLETE", "重规划前序步骤缺少实际完成记录，不允许假定为已完成");
                return null;
            }
            Map<String, Object> preserved = new java.util.LinkedHashMap<>(original);
            preserved.put("executionResult", completed.getExecutionResult());
            preserved.put("outputParams", SceneParamsPrivacyGuard.sanitize(parseObject(completed.getOutputParams())));
            preserved.put("originalCommandId", completed.getCommandId());
            completedSteps.add(preserved);
        }

        List<String> allowedTypes=null;
        String definitionConstraint=null;
        if (definitions!=null && task.getTaskFamily()!=null) {
            var definition=definitions.findByDefinitionCode(task.getTaskFamily());
            if (definition.isPresent()) {
                String description=definition.get().getConstraintDescription();
                definitionConstraint=description;
                try { allowedTypes=MAPPER.readValue(definition.get().getAvailableCapabilityTypes(),List.class); }
                catch (Exception ex) { toPendingManual(task, failedStepSeq, "ERR_TASK_DEFINITION_INVALID", "任务定义能力范围无法解析，禁止重新规划执行"); return null; }
            }
        }

        List<String> requiredCapabilities = originalSteps.stream()
                .filter(s -> asInteger(s.get("stepSeq")) >= failedStepSeq)
                .map(s -> String.valueOf(s.get("capabilityType")))
                .distinct().toList();

        List<String> contextCapabilities=allowedTypes==null ? requiredCapabilities : allowedTypes;
        ContextSnapshot snapshot = contextSnapshotService.buildSnapshot(taskId, contextCapabilities);
        taskEventService.append(taskId, "CONTEXT_SNAPSHOT_GENERATED", "SYSTEM", null,
                "局部重新规划重建上下文快照" + snapshot.getSnapshotCode());

        PlanningRequest request = new PlanningRequest();
        request.setRequestId(UUID.randomUUID().toString());
        request.setTaskGoal(SceneParamsPrivacyGuard.sanitizeGoal(task.getTaskGoal()));
        request.setTaskFamily(task.getTaskFamily());
        request.setSceneParams(SceneParamsPrivacyGuard.sanitize(parseObject(task.getSceneParams())));
        request.setCapabilityContext(contextSnapshotService.capabilityContext(snapshot, contextCapabilities));
        List<String> constraints=new ArrayList<>(List.of("不得下发运动安全控制指令", "保留已完成步骤不变", "仅替换步骤" + failedStepSeq + "及其后续步骤", "本次异常: " + reason));
        Object originalConstraints=parseObject(task.getGoalParsingResult()).get("constraints");
        if (originalConstraints instanceof List<?> values) values.stream().filter(java.util.Objects::nonNull).map(String::valueOf).forEach(constraints::add);
        if (definitionConstraint!=null && !definitionConstraint.isBlank()) constraints.add(definitionConstraint);
        request.setConstraints(constraints.stream().distinct().toList());
        request.setRemainingStepQuota(remainingQuota);
        request.setCompletedSteps(completedSteps);

        // A failed/timeout attempt still consumes the single opportunity required by SRS_F019.
        if (taskMapper.claimReplan(taskId,reason)!=1) {
            taskEventService.append(taskId,"REPLAN_DUPLICATE_IGNORED","SYSTEM",null,"重新规划机会已由另一请求占用，未重复调用模型");
            return null;
        }
        task.setReplanUsed(true);
        task.setReplanningReason(reason);
        taskMapper.update(task);

        PlanningResponse response = null;
        Throwable callException = null;
        long callStarted = System.nanoTime();
        Long replanCallLogId = null;
        try (com.airport.ai.planning.PlanningModelCallContext.Scope scope = com.airport.ai.planning.PlanningModelCallContext.open()) {
            try {
                response = planningModelService.generatePlan(request);
            } catch (Exception e) {
                callException = e;
                response = null;
            }
            if (planningModelCallLogService != null) {
                replanCallLogId = planningModelCallLogService.recordPlanning(
                        taskId, task.getTaskCode(), com.airport.ai.planning.PlanningModelCallLog.CALL_TYPE_REPLANNING,
                        request, response, callException, scope.draft(), (System.nanoTime() - callStarted) / 1_000_000);
            }
        }

        // 异常路径4a：规划请求超时或模型不可用
        if (response == null || !response.isSuccess()) {
            com.airport.ai.event.TaskEvent failEv = taskEventService.append(taskId, "REPLAN_FAILED", "SYSTEM", "ERR_REPLANNING_MODEL_FAILED",
                    "局部重新规划调用模型失败: " + (response == null ? "响应为空" : response.getErrorMessage()));
            if (planningModelCallLogService != null && replanCallLogId != null && failEv != null) {
                planningModelCallLogService.bindTaskEvent(replanCallLogId, failEv.getId());
            }
            toPendingManual(task, failedStepSeq, "ERR_REPLANNING_MODEL_FAILED", "局部重新规划失败：规划模型服务不可用或超时");
            return null;
        }

        List<Map<String, Object>> newTailSteps = response.getPlanSteps();
        if (newTailSteps == null || newTailSteps.isEmpty() || PlanStepRules.executableCount(newTailSteps) > remainingQuota) {
            com.airport.ai.event.TaskEvent limitEv = taskEventService.append(taskId, "REPLAN_FAILED", "SYSTEM", "ERR_STEP_LIMIT_EXCEEDED",
                    "新计划替换的可执行步骤数" + PlanStepRules.executableCount(newTailSteps) + "超过剩余额度" + remainingQuota + "或为空（已完成"
                            + completedSteps.size() + "步，条件节点不计数、分支动作计数）");
            if (planningModelCallLogService != null && replanCallLogId != null && limitEv != null) {
                planningModelCallLogService.bindTaskEvent(replanCallLogId, limitEv.getId());
            }
            toPendingManual(task, failedStepSeq, "ERR_STEP_LIMIT_EXCEEDED", "局部重新规划失败：新计划步骤数超过剩余额度");
            return null;
        }

        // 模型返回的替换步骤stepSeq通常从1起算，须重新编号以衔接在已完成步骤之后，避免序号冲突
        List<Map<String, Object>> renumberedTail = new ArrayList<>();
        Map<Integer, Integer> renumbered = new java.util.HashMap<>();
        int nextSeq = failedStepSeq;
        for (Map<String, Object> step : newTailSteps) {
            Integer originalSeq = asInteger(step.get("stepSeq"));
            renumbered.put(originalSeq == null ? nextSeq - failedStepSeq + 1 : originalSeq, nextSeq);
            Map<String, Object> copy = new java.util.LinkedHashMap<>(step);
            copy.put("stepSeq", nextSeq++);
            renumberedTail.add(copy);
        }
        // 分支动作引用的条件节点序号随重新编号同步；找不到所属条件节点的引用置为-1交给结构校验拒绝
        for (Map<String, Object> step : renumberedTail) {
            Integer owner = PlanStepRules.branchOf(step);
            if (owner != null) step.put("branchOf", renumbered.getOrDefault(owner, -1));
        }
        // 条件节点不计数、不下发；冻结版本只保存可执行步骤（折叠后分支动作带branchCondition）
        List<Map<String, Object>> actionTail = PlanStepRules.foldConditionNodes(renumberedTail);
        List<Map<String, Object>> mergedSteps = new ArrayList<>(completedSteps);
        mergedSteps.addAll(actionTail);

        List<Map<String, Object>> snapshotAgents = contextSnapshotService.parseAgents(snapshot.getAgents());
        // Completed frozen actions retain their actual results and do not require currently online devices.
        String expectedCompletionCondition = resolveExpectedCompletionCondition(task);
        PlanValidationResult validation = expectedCompletionCondition != null
                ? planValidationService.validate(renumberedTail, snapshotAgents, allowedTypes, task.getTaskFamily(), failedStepSeq - 1, taskId, expectedCompletionCondition)
                : planValidationService.validate(renumberedTail, snapshotAgents, allowedTypes, task.getTaskFamily(), failedStepSeq - 1, taskId);
        planValidationService.requireCoreScenarioCoverage(mergedSteps, task.getTaskFamily(), validation);
        if (mergedSteps.size() > MAX_STEPS) validation.failStructure("最终路径超过五步", null, "ERR_STEP_LIMIT_EXCEEDED");
        List<Map<String, Object>> storedSteps = validation.isAllPassed() ? mergedSteps : new ArrayList<>(completedSteps);
        if (!validation.isAllPassed()) storedSteps.addAll(renumberedTail);

        PlanVersion newVersion = new PlanVersion();
        newVersion.setTaskId(taskId);
        newVersion.setVersionNo((int) (planVersionMapper.countByTaskId(taskId) + 1));
        newVersion.setSource("AUTONOMOUS");
        newVersion.setSnapshotId(snapshot.getSnapshotCode());
        newVersion.setPlanSteps(toJson(storedSteps));
        newVersion.setConfidence(response.getConfidence());
        newVersion.setStructureCheckResult(validation.getStructureCheckResult());
        newVersion.setCapabilityCheckResult(validation.getCapabilityCheckResult());
        newVersion.setConstraintCheckResult(validation.getConstraintCheckResult());
        newVersion.setValidationErrors(toJson(validation.getErrors()));
        planVersionMapper.insert(newVersion);

        task.setReplanUsed(true);
        task.setReplanningReason(reason);
        taskMapper.update(task);

        // 异常路径5b：新版本三类校验不通过
        if (!validation.isAllPassed()) {
            String primaryReason = validation.getErrors().isEmpty() ? "ERR_VALIDATION_FAILED" : validation.getErrors().get(0).getReasonCode();
            StringBuilder summary = new StringBuilder("重新规划后新计划版本").append(newVersion.getVersionNo())
                    .append("三类校验未通过: ").append(validation.getErrors().size()).append("项错误");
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
            com.airport.ai.event.TaskEvent failValEv = taskEventService.append(taskId, "REPLAN_FAILED", "SYSTEM", primaryReason, summary.toString());
            if (planningModelCallLogService != null && replanCallLogId != null && failValEv != null) {
                planningModelCallLogService.bindTaskEvent(replanCallLogId, failValEv.getId());
            }
            toPendingManual(task, failedStepSeq, primaryReason, "局部重新规划失败：新计划版本三类校验未通过: " + primaryReason);
            return null;
        }

        newVersion.setFrozenAt(LocalDateTime.now());
        planVersionMapper.update(newVersion);
        com.airport.ai.event.TaskEvent passValEv = taskEventService.append(taskId, "PLAN_VALIDATED", "SYSTEM", null,
                "重新规划后新计划版本" + newVersion.getVersionNo() + "三类校验全部通过，已冻结");
        if (planningModelCallLogService != null && replanCallLogId != null && passValEv != null) {
            planningModelCallLogService.bindTaskEvent(replanCallLogId, passValEv.getId());
        }

        // 5.4.5：新版本仍须过监督判定，判高风险则按5.4.6自动基线降级（业务规则9）
        int minCandidateCount = actionTail.stream().map(step -> String.valueOf(step.get("capabilityType"))).distinct()
                .mapToInt(cap -> contextSnapshotService.countAvailableCandidates(snapshot, cap, task.getTaskFamily()))
                .min().orElse(0);
        RiskAssessmentResult riskResult;
        try {
            riskResult = riskAssessmentService.assess(newVersion, task.getTaskFamily(), snapshot.getGeneratedAt(),
                    Boolean.TRUE.equals(response.getCandidateDiverse()), minCandidateCount);
        } catch (Exception e) {
            taskEventService.append(taskId, "SUPERVISION_JUDGED", "SYSTEM", "ERR_SUPERVISION_UNAVAILABLE",
                    "重新规划后监督服务不可用: " + e.getMessage());
            toPendingManual(task, failedStepSeq, "ERR_SUPERVISION_UNAVAILABLE", "局部重新规划后监督判定失败：" + e.getMessage());
            return null;
        }

        newVersion.setRiskLevel(riskResult.getRiskLevel());
        newVersion.setRiskReasonCode(riskResult.getRiskReasonCode());
        newVersion.setJudgmentBasis(riskResult.getJudgmentBasis());
        newVersion.setRuleSetVersion(riskResult.getRuleSetVersion());
        planVersionMapper.update(newVersion);
        // SRS_F014.R10：判定结果、原因码、判定依据、置信度、所用规则集版本和处置策略写入任务事件时间线
        taskEventService.append(taskId, "SUPERVISION_JUDGED", "SYSTEM", riskResult.getRiskReasonCode(),
                riskResult.timelineDetail("重新规划后监督判定"));

        if ("HIGH".equals(riskResult.getRiskLevel())) {
            return downgradeReplanned(task, completedSteps, failedStepSeq, remainingQuota, riskResult);
        }
        if (!"LOW".equals(riskResult.getRiskLevel())) {
            taskEventService.append(taskId, "REPLAN_FAILED", "SYSTEM", "ERR_REPLAN_RISK_UNDETERMINED",
                    "重新规划后新计划版本风险无法确定，转人工处理");
            toPendingManual(task, failedStepSeq, "ERR_REPLAN_RISK_UNDETERMINED", "局部重新规划后监督风险无法确定");
            return null;
        }

        task.setCurrentPlanVersionId(newVersion.getId());
        task.setStatus(TaskStatus.PENDING_ASSIGNMENT);
        task.setFailureReason(null);
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.update(task);
        taskEventService.append(taskId, "REPLAN_SUCCEEDED", "SYSTEM", null,
                "局部重新规划成功，新计划版本" + newVersion.getVersionNo() + "已冻结，任务重新进入待分配");

        return new PlanStartInfo(taskId, newVersion.getId(), failedStepSeq);
    }

    /** High-risk replanning follows 5.4.6 while retaining actually completed actions. */
    private PlanStartInfo downgradeReplanned(Task task, List<Map<String, Object>> completedSteps,
                                             int failedStepSeq, int remainingQuota, RiskAssessmentResult risk) {
        Long taskId = task.getId();
        Optional<BaselineTemplate> matched = task.getTaskFamily() == null ? Optional.empty()
                : baselineTemplateService.matchForDowngrade(task.getTaskFamily());
        if (matched.isEmpty()) {
            baselineUnavailable(task, "无匹配的已启用基线模板");
            return null;
        }
        BaselineTemplate template = matched.get();
        List<Map<String, Object>> templateSteps;
        Map<String, Object> scene = new java.util.LinkedHashMap<>(parseObject(task.getSceneParams()));
        try {
            templateSteps = normalizeTemplateSteps(parseSteps(template.getSteps()));
            @SuppressWarnings("unchecked")
            Map<String, Object> parsedGoal = task.getGoalParsingResult() == null ? Map.of()
                    : MAPPER.readValue(task.getGoalParsingResult(), Map.class);
            // 与首次降级同一规则：显式场景参数 > 目标理解解析值 > 模板默认值（DEF-S3-085）
            TemplateInputBinder.Result bound = TemplateInputBinder.bindScenario(template, task.getTaskFamily(), scene, parsedGoal);
            if (TemplateInputBinder.hasUnresolvedGoalLocation(task.getTaskGoal(), parsedGoal,
                    bound.defaultedLocations(), bound.values())) {
                taskEventService.append(task.getId(), "BASELINE_INPUT_DEFAULTED", "SYSTEM", "ERR_LOCATION_UNRESOLVED",
                        "原任务目标要求特定地点但目标理解未给出可用目的地且无显式场景参数，拒绝以模板默认地点执行: "
                                + bound.defaultedLocations());
                baselineUnavailable(task, "原目标要求地点但未解析出可用目的地且无显式场景参数，拒绝以模板默认地点执行: "
                        + bound.defaultedLocations());
                return null;
            }
            scene.putAll(bound.values());
            if (!bound.fromParsedGoal().isEmpty()) {
                taskEventService.append(task.getId(), "BASELINE_INPUT_BOUND", "SYSTEM", null,
                        "基线模板输入取自目标理解解析结果: " + bound.fromParsedGoal());
            }
            if (!bound.defaultedLocations().isEmpty()) {
                taskEventService.append(task.getId(), "BASELINE_INPUT_DEFAULTED", "SYSTEM", "WARN_LOCATION_DEFAULTED",
                        "任务未提供也未能解析以下地点，使用了模板默认值: " + bound.defaultedLocations());
            }
        } catch (Exception ex) {
            baselineUnavailable(task, "基线模板步骤或输入无法绑定: " + ex.getMessage());
            return null;
        }

        // A completed action may only be skipped when the template has the same
        // capability and completion condition at that position. Otherwise an
        // automatic switch could silently repeat or omit a physical action.
        if (templateSteps.size() <= completedSteps.size()) {
            baselineUnavailable(task, "基线模板没有可替换的剩余步骤");
            return null;
        }
        for (int index = 0; index < completedSteps.size(); index++) {
            Map<String, Object> completed = completedSteps.get(index);
            Map<String, Object> baseline = templateSteps.get(index);
            Object completedCondition = completed.get("completionCondition");
            Object baselineCondition = baseline.get("completionCondition");
            if (!Objects.equals(completed.get("capabilityType"), baseline.get("capabilityType"))
                    || completedCondition == null || String.valueOf(completedCondition).isBlank()
                    || !Objects.equals(completedCondition, baselineCondition)) {
                baselineUnavailable(task, "基线模板前缀与已完成步骤不一致，禁止重复或跳过动作");
                return null;
            }
        }
        List<Map<String, Object>> tail = new ArrayList<>();
        int sequence = failedStepSeq;
        for (Map<String, Object> step : templateSteps.subList(completedSteps.size(), templateSteps.size())) {
            Map<String, Object> copy = new java.util.LinkedHashMap<>(step);
            copy.put("stepSeq", sequence++);
            tail.add(copy);
        }
        bindTemplateParamMapping(tail, scene);
        if (tail.size() > remainingQuota) {
            baselineUnavailable(task, "基线模板剩余步骤超过五步路径额度" + remainingQuota);
            return null;
        }
        List<Map<String, Object>> merged = new ArrayList<>(completedSteps);
        merged.addAll(tail);
        List<String> capabilities = tail.stream().map(s -> String.valueOf(s.get("capabilityType"))).distinct().toList();
        ContextSnapshot snapshot = contextSnapshotService.buildSnapshot(taskId, capabilities);
        taskEventService.append(taskId, "CONTEXT_SNAPSHOT_GENERATED", "SYSTEM", null,
                "重规划高风险基线降级快照" + snapshot.getSnapshotCode());
        String expectedCompletionCondition = resolveExpectedCompletionCondition(task);
        PlanValidationResult validation = expectedCompletionCondition != null
                ? planValidationService.validate(tail, contextSnapshotService.parseAgents(snapshot.getAgents()), null, task.getTaskFamily(), 0, taskId, expectedCompletionCondition)
                : planValidationService.validate(tail, contextSnapshotService.parseAgents(snapshot.getAgents()), null, task.getTaskFamily(), 0, taskId);
        planValidationService.requireCoreScenarioCoverage(merged, task.getTaskFamily(), validation);
        if (merged.size() > MAX_STEPS) validation.failStructure("最终路径超过五步", null, "ERR_STEP_LIMIT_EXCEEDED");

        PlanVersion baselineVersion = new PlanVersion();
        baselineVersion.setTaskId(taskId);
        baselineVersion.setVersionNo((int) (planVersionMapper.countByTaskId(taskId) + 1));
        baselineVersion.setSource("BASELINE_TEMPLATE");
        baselineVersion.setBaselineTemplateId(template.getId());
        baselineVersion.setRuleSetVersion(template.getTemplateVersion());
        baselineVersion.setSnapshotId(snapshot.getSnapshotCode());
        baselineVersion.setPlanSteps(toJson(merged));
        baselineVersion.setStructureCheckResult(validation.getStructureCheckResult());
        baselineVersion.setCapabilityCheckResult(validation.getCapabilityCheckResult());
        baselineVersion.setConstraintCheckResult(validation.getConstraintCheckResult());
        baselineVersion.setValidationErrors(toJson(validation.getErrors()));
        if (!validation.isAllPassed()) {
            planVersionMapper.insert(baselineVersion);
            String primaryReason = validation.getErrors().isEmpty() ? "ERR_TEMPLATE_VALIDATION_FAILED" : validation.getErrors().get(0).getReasonCode();
            baselineUnavailable(task, "基线模板三类校验未通过: " + primaryReason);
            return null;
        }
        baselineVersion.setFrozenAt(LocalDateTime.now());
        planVersionMapper.insert(baselineVersion);

        task.setSceneParams(toJson(scene));
        task.setCurrentPlanVersionId(baselineVersion.getId());
        task.setDowngradeReason("局部重新规划后监督判定高风险: " + risk.getRiskReasonCode());
        task.setFailureReason(null);
        task.setStatus(TaskStatus.DOWNGRADING);
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.update(task);
        String matchBasis = baselineTemplateService != null ? baselineTemplateService.formatSelectionBasis(template, task.getTaskFamily()) : "";
        String downgradeDetail = "局部重规划后切换至基线模板" + template.getTemplateName() + "(" + template.getTemplateVersion()
                + ")，保留" + completedSteps.size() + "个已完成步骤，剩余额度" + remainingQuota;
        if (matchBasis != null && !matchBasis.isBlank()) {
            downgradeDetail += "，" + matchBasis;
        }
        taskEventService.append(taskId, "BASELINE_DOWNGRADED", "SYSTEM", risk.getRiskReasonCode(), downgradeDetail);
        return new PlanStartInfo(taskId, baselineVersion.getId(), failedStepSeq);
    }

    private <T> T executeInNewTransaction(java.util.concurrent.Callable<T> action) {
        if (transactionManager == null) {
            try {
                return action.call();
            } catch (RuntimeException re) {
                throw re;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template.execute(status -> {
            try {
                return action.call();
            } catch (RuntimeException re) {
                throw re;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private void startExecutionInTransaction(Long taskId, Long planVersionId, Integer resumeFromStepSeq) {
        if (transactionManager == null) {
            taskExecutionOrchestrator.startExecution(taskId, planVersionId, resumeFromStepSeq);
            return;
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.execute(status -> {
            taskExecutionOrchestrator.startExecution(taskId, planVersionId, resumeFromStepSeq);
            return null;
        });
    }

    private void commitExecutionFailure(Long taskId, Integer failedStepSeq, Throwable ex) {
        executeInNewTransaction(() -> {
            Task task = taskMapper.findById(taskId).orElse(null);
            if (task == null) return null;
            taskEventService.append(taskId, "REPLAN_FAILED", "SYSTEM", "ERR_REPLAN_EXECUTION_FAILED",
                    "局部重新规划后启动执行失败: " + ex.getMessage());
            toPendingManual(task, failedStepSeq, "ERR_REPLAN_EXECUTION_FAILED", "局部重新规划后启动执行失败: " + ex.getMessage());
            return null;
        });
    }

    private void baselineUnavailable(Task task, String detail) {
        taskEventService.append(task.getId(), "REPLAN_FAILED", "SYSTEM", "ERR_REPLAN_BASELINE_UNAVAILABLE", detail);
        toPendingManual(task, null, "ERR_REPLAN_BASELINE_UNAVAILABLE", "局部重规划高风险降级失败：" + detail);
    }

    private List<Map<String, Object>> normalizeTemplateSteps(List<Map<String, Object>> steps) {
        // 预置F2模板步骤无stepSeq，按模板顺序补稳定序号（从1起），否则分配表step_seq非空约束失败（DEF-S3-075）
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger();
        return steps.stream().map(step -> {
            Map<String, Object> normalized = new java.util.LinkedHashMap<>(step);
            int position = seq.incrementAndGet();
            if (normalized.get("stepSeq") == null) normalized.put("stepSeq", position);
            // 仅字段整体缺失时派生默认值；显式null/空串/空白保持原值交给结构硬校验拒绝（SRS_F012.R04）
            PlanStepRules.defaultIfAbsent(normalized, "stepGoal", "执行" + normalized.get("capabilityType") + "能力（基线模板步骤）");
            PlanStepRules.defaultIfAbsent(normalized, "precondition", "候选设备在线且空闲");
            PlanStepRules.defaultIfAbsent(normalized, "failureHandling", "重试一次或转人工处理");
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

    private void toPendingManual(Task task, String reason) {
        toPendingManual(task, null, "ERR_REPLAN_FAILED", reason);
    }

    private void toPendingManual(Task task, Integer stepSeq, String reasonCode, String reason) {
        task.setStatus(TaskStatus.PENDING_MANUAL);
        task.setFailureReason(reason);
        task.setUpdatedAt(LocalDateTime.now());
        taskMapper.update(task);
        // 状态转移须在时间线可见（DEF-S3-066、F015.R08/F020.R01）
        taskEventService.append(task.getId(), "TASK_PENDING_MANUAL", "SYSTEM",
                reasonCode != null ? reasonCode : "ERR_REPLAN_FAILED", reason);
        if (taskExceptionMapper != null) {
            TaskException ex = new TaskException();
            ex.setTaskId(task.getId());
            ex.setStepSeq(stepSeq);
            ex.setExceptionType("REPLAN_FAILED");
            ex.setReasonCode(reasonCode != null ? reasonCode : "ERR_REPLAN_FAILED");
            ex.setOccurredAt(LocalDateTime.now());
            ex.setRecoveryAction("局部重新规划");
            ex.setRecoveryResult("FAILED");
            ex.setImpactConclusion("局部重新规划失败，转人工处理");
            ex.setExceptionStatus("RESOLVED");
            ex.setResolvedAt(LocalDateTime.now());
            ex.setResolvedBy("SYSTEM");
            taskExceptionMapper.insert(ex);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> parseSteps(String json) {
        try {
            return MAPPER.readValue(json, List.class);
        } catch (Exception e) {
            throw new RuntimeException("解析计划步骤失败", e);
        }
    }

    private Integer asInteger(Object value) {
        if (value == null) return null;
        if (value instanceof Integer i) return i;
        if (value instanceof Number n) return n.intValue();
        try { return Integer.parseInt(value.toString()); } catch (NumberFormatException e) { return null; }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseObject(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try { return MAPPER.readValue(json, Map.class); }
        catch (Exception ex) { throw new IllegalStateException("任务场景或已完成结果无法解析", ex); }
    }

    private String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new RuntimeException("序列化失败", e);
        }
    }

    private String resolveDefinitionConstraint(Task task) {
        if (task == null || definitions == null || task.getTaskFamily() == null) return null;
        return definitions.findByDefinitionCode(task.getTaskFamily())
                .map(com.airport.ai.taskdef.TaskDefinition::getConstraintDescription)
                .filter(c -> !c.isBlank())
                .orElse(null);
    }

    private String resolveExpectedCompletionCondition(Task task) {
        if (task == null) return null;
        List<String> conditions = new ArrayList<>();
        java.util.Set<String> lockedKeys = new java.util.HashSet<>();

        // 1. 结构化任务定义硬约束（最高权威基线，已声明字段锁定，绝不接受下游覆盖与篡改，DEF-S3-094）
        if (definitions != null && task.getTaskFamily() != null) {
            var def = definitions.findByDefinitionCode(task.getTaskFamily());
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
}
