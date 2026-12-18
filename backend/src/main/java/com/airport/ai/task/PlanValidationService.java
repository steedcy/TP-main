package com.airport.ai.task;

import com.airport.ai.device.DeviceCapabilityMapper;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 对应5.4.4计划三类校验（结构/能力/约束），为硬性闸门，通过前不得分配设备、不得下发
 * 任何指令（业务规则9）。B4候选计划生成与B7基线模板降级共用本校验器，输入统一为
 * List&lt;Map&lt;String,Object&gt;&gt;格式的步骤清单，不关心计划来源。能力是否存在的
 * 设备类型边界判定（5.2.4A）已在快照构建阶段完成——ContextSnapshotService只采集
 * DeviceCapability.capabilityStatus=ENABLED的能力，这些能力创建时已通过越界校验，
 * 故本类不重复调用DeviceTypeCapabilityService。
 */
@Service
public class PlanValidationService {

    private static final int MAX_STEPS = 5;
    private static final java.util.regex.Pattern REFERENCED_PREDECESSOR = java.util.regex.Pattern.compile(
            "(?:(?:前置步骤|依赖步骤|依赖第?|前置)\\s*(\\d+)(?:步)?|(?:第?\\s*(\\d+)\\s*步|步骤\\s*(\\d+))\\s*(?:完成后?|之后|后)|after\\s+step\\s*(\\d+)|depends\\s+on\\s+(?:step\\s*)?(\\d+))",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    private final DeviceCapabilityMapper deviceCapabilityMapper;
    private final com.airport.ai.taskdef.TaskDefinitionMapper taskDefinitionMapper;
    private final TaskMapper taskMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TerminalMapMapper terminalMapMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SpatialRuleConfig spatialRuleConfig;
    @org.springframework.beans.factory.annotation.Value("${app.device.fixed-device-strict-zone:true}")
    private boolean fixedDeviceStrictZone = true;
    @org.springframework.beans.factory.annotation.Value("${app.device.fixed-max-service-distance:650}")
    private double fixedMaxServiceDistance = 650.0;
    @org.springframework.beans.factory.annotation.Value("${app.device.robot-max-service-distance:1600}")
    private double robotMaxServiceDistance = 1600.0;

    private boolean strictZoneEnabled() {
        return spatialRuleConfig != null ? spatialRuleConfig.isFixedDeviceStrictZone() : fixedDeviceStrictZone;
    }

    private double fixedMaxDist() {
        return spatialRuleConfig != null ? spatialRuleConfig.getFixedMaxServiceDistance() : fixedMaxServiceDistance;
    }

    private double robotMaxDist() {
        return spatialRuleConfig != null ? spatialRuleConfig.getRobotMaxServiceDistance() : robotMaxServiceDistance;
    }

    public void setTerminalMapMapper(TerminalMapMapper terminalMapMapper) {
        this.terminalMapMapper = terminalMapMapper;
    }

    public PlanValidationService(DeviceCapabilityMapper deviceCapabilityMapper) {
        this(deviceCapabilityMapper, null, null);
    }

    public PlanValidationService(DeviceCapabilityMapper deviceCapabilityMapper,
                                 @org.springframework.lang.Nullable
                                 com.airport.ai.taskdef.TaskDefinitionMapper taskDefinitionMapper) {
        this(deviceCapabilityMapper, taskDefinitionMapper, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public PlanValidationService(DeviceCapabilityMapper deviceCapabilityMapper,
                                 @org.springframework.lang.Nullable
                                 com.airport.ai.taskdef.TaskDefinitionMapper taskDefinitionMapper,
                                 @org.springframework.lang.Nullable
                                 TaskMapper taskMapper) {
        this.deviceCapabilityMapper = deviceCapabilityMapper;
        this.taskDefinitionMapper = taskDefinitionMapper;
        this.taskMapper = taskMapper;
    }

    public com.airport.ai.taskdef.TaskDefinitionMapper getTaskDefinitionMapper() {
        return taskDefinitionMapper;
    }

    public TaskMapper getTaskMapper() {
        return taskMapper;
    }

    /**
     * @param steps           待校验步骤清单
     * @param snapshotAgents  规划上下文快照中的代理清单（ContextSnapshotService.parseAgents的产出），
     *                        用于能力校验"存在可承接该步骤的候选代理、代理在线"
     */
    public PlanValidationResult validate(List<Map<String, Object>> steps, List<Map<String, Object>> snapshotAgents) {
        return validate(steps, snapshotAgents, null);
    }

    /**
     * @param allowedCapabilityTypes 任务定义（5.6.1）声明的可用能力类型清单，非null时约束校验
     *                                要求每个步骤所需能力必须在该清单内，超出即判定约束不通过——
     *                                这是把任务定义"约束条件"自由文本落地为可执行校验的折中方案：
     *                                自由文本本身不做语义解析，只有能力类型范围是可执行约束。
     *                                传null表示不做该项约束（供无任务定义关联的历史/降级路径兼容）。
     */
    @SuppressWarnings("unchecked")
    public PlanValidationResult validate(List<Map<String, Object>> steps, List<Map<String, Object>> snapshotAgents,
                                          List<String> allowedCapabilityTypes) {
        return validate(steps, snapshotAgents, allowedCapabilityTypes, null);
    }

    @SuppressWarnings("unchecked")
    public PlanValidationResult validate(List<Map<String, Object>> steps, List<Map<String, Object>> snapshotAgents,
                                          List<String> allowedCapabilityTypes, String taskFamily) {
        return validate(steps, snapshotAgents, allowedCapabilityTypes, taskFamily, 0, null);
    }

    @SuppressWarnings("unchecked")
    public PlanValidationResult validate(List<Map<String, Object>> steps, List<Map<String, Object>> snapshotAgents,
                                          List<String> allowedCapabilityTypes, String taskFamily, int completedPrefixCount) {
        return validate(steps, snapshotAgents, allowedCapabilityTypes, taskFamily, completedPrefixCount, null);
    }

    @SuppressWarnings("unchecked")
    public PlanValidationResult validate(List<Map<String, Object>> steps, List<Map<String, Object>> snapshotAgents,
                                          List<String> allowedCapabilityTypes, String taskFamily,
                                          int completedPrefixCount, Long currentTaskId) {
        return validate(steps, snapshotAgents, allowedCapabilityTypes, taskFamily, completedPrefixCount, currentTaskId, null);
    }

    @SuppressWarnings("unchecked")
    public PlanValidationResult validate(List<Map<String, Object>> steps, List<Map<String, Object>> snapshotAgents,
                                          List<String> allowedCapabilityTypes, String taskFamily,
                                          Long currentTaskId, String expectedCompletionCondition) {
        return validate(steps, snapshotAgents, allowedCapabilityTypes, taskFamily, 0, currentTaskId, expectedCompletionCondition);
    }

    @SuppressWarnings("unchecked")
    public PlanValidationResult validate(List<Map<String, Object>> steps, List<Map<String, Object>> snapshotAgents,
                                          List<String> allowedCapabilityTypes, String taskFamily,
                                          int completedPrefixCount, Long currentTaskId,
                                          String expectedCompletionCondition) {
        return validate(steps, snapshotAgents, allowedCapabilityTypes, taskFamily, completedPrefixCount, currentTaskId, expectedCompletionCondition, null);
    }

    @SuppressWarnings("unchecked")
    public PlanValidationResult validate(List<Map<String, Object>> steps, List<Map<String, Object>> snapshotAgents,
                                          List<String> allowedCapabilityTypes, String taskFamily,
                                          int completedPrefixCount, Long currentTaskId,
                                          String expectedCompletionCondition,
                                          String constraintDescription) {
        PlanValidationResult result = new PlanValidationResult();
        if (steps == null || steps.isEmpty()) {
            result.failStructure("计划必须包含至少一个步骤", null, "ERR_STEP_FIELD_MISSING");
            return result;
        }

        if ((constraintDescription == null || constraintDescription.isBlank()) && taskDefinitionMapper != null) {
            try {
                String effectiveFamily = taskFamily;
                if ((effectiveFamily == null || effectiveFamily.isBlank()) && currentTaskId != null && taskMapper != null) {
                    effectiveFamily = taskMapper.findById(currentTaskId).map(Task::getTaskFamily).orElse(null);
                }
                if (effectiveFamily != null && !effectiveFamily.isBlank()) {
                    constraintDescription = taskDefinitionMapper.findByDefinitionCode(effectiveFamily)
                            .map(com.airport.ai.taskdef.TaskDefinition::getConstraintDescription)
                            .orElse(null);
                }
            } catch (Exception ignored) {
            }
        }

        // 1. 结构校验：步骤数≤5、字段完整、顺序与依赖合法、无循环、无无限轮次协商
        // 条件节点不计数、条件分支中的业务动作计数（SRS_F012.R01/R02）；超限直接失败，不截断
        int executableCount = PlanStepRules.executableCount(steps);
        if (executableCount > MAX_STEPS) {
            result.failStructure("可执行步骤数(" + executableCount + ")超过上限5（条件节点不计数，分支动作计数），系统不做自动截断",
                    null, "ERR_STEP_LIMIT_EXCEEDED");
        }
        if (executableCount == 0) {
            result.failStructure("计划必须包含至少一个可执行步骤", null, "ERR_STEP_FIELD_MISSING");
        }
        Set<Integer> seenStepSeq = new HashSet<>();
        Set<Integer> conditionSeqs = new HashSet<>();
        Set<Integer> actionSeqs = new HashSet<>();
        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> step = steps.get(i);
            Integer stepSeq = asInteger(step.get("stepSeq"));
            if (stepSeq == null) stepSeq = i + 1;
            if (!seenStepSeq.add(stepSeq)) {
                result.failStructure("步骤序号重复，可能存在循环引用", stepSeq, "ERR_STEP_DUPLICATE_SEQ");
            }
            if (PlanStepRules.isConditionNode(step)) {
                // 条件节点只表达分支判断：要有判断文字，不得含循环/动态代码，不要求能力和设备
                conditionSeqs.add(stepSeq);
                if (PlanStepRules.conditionText(step) == null) {
                    result.failStructure("条件节点缺少判断条件（condition）", stepSeq, "ERR_STEP_FIELD_MISSING");
                }
                for (String field : List.of("condition", "stepGoal")) {
                    String hit = unsupportedControlFlow(step.get(field));
                    if (hit != null) {
                        result.failStructure("条件节点" + field + "含不支持的控制流或动态执行内容（" + hit + "）", stepSeq, "ERR_STEP_LOOP_DETECTED");
                    }
                }
                continue;
            }
            actionSeqs.add(stepSeq);
            Integer branchOwner = PlanStepRules.branchOf(step);
            if (branchOwner != null && (!conditionSeqs.contains(branchOwner) || branchOwner >= stepSeq)) {
                result.failStructure("分支动作引用不存在或位置靠后的条件节点" + branchOwner, stepSeq, "ERR_STEP_DEPENDENCY_ORDER");
            }
            // 步骤六项（SRS_F012.R04）：目标、能力、输入参数、前置条件、完成条件、失败处理，缺任一项都不得冻结。
            // 缺失、null、空串、纯空白、非文本都算缺失，自主规划、基线模板、重规划三种来源共用本校验。
            for (String field : List.of("stepGoal", "capabilityType", "precondition", "completionCondition", "failureHandling")) {
                Object value = step.get(field);
                if (isBlank(value)) {
                    result.failStructure("步骤字段不完整，缺少: " + field, stepSeq, "ERR_STEP_FIELD_MISSING");
                } else if (!(value instanceof String)) {
                    result.failStructure("步骤字段不完整，缺少: " + field + "（须为文本）", stepSeq, "ERR_STEP_FIELD_MISSING");
                }
            }
            if (!(step.get("inputParams") instanceof Map<?, ?>)) {
                result.failStructure("步骤字段不完整，缺少: inputParams（须为对象，可为空对象）", stepSeq, "ERR_STEP_FIELD_MISSING");
            }
            // 不支持循环、动态代码生成执行和无限轮次协商（SRS_F012.R03）：文字字段里的循环/动态代码/无限协商也拒绝
            for (String field : List.of("stepGoal", "precondition", "completionCondition", "failureHandling", "branchCondition")) {
                String hit = unsupportedControlFlow(step.get(field));
                if (hit != null) {
                    result.failStructure("步骤" + field + "含不支持的控制流或动态执行内容（" + hit + "）", stepSeq, "ERR_STEP_LOOP_DETECTED");
                }
            }
            Object paramMapping = step.get("inputParams");
            if (paramMapping instanceof Map<?, ?> mapping && containsLoopMarker(mapping)) {
                result.failStructure("步骤包含循环/动态代码生成标记，平台不支持", stepSeq, "ERR_STEP_LOOP_DETECTED");
            }
            // inputParams里的文字值同样不得携带循环或动态代码（SRS_F012.R03检测范围含inputParams）
            String paramHit = unsupportedInParams(paramMapping);
            if (paramHit != null) {
                result.failStructure("步骤inputParams含不支持的控制流或动态执行内容（" + paramHit + "）", stepSeq, "ERR_STEP_LOOP_DETECTED");
            }
            if (step.get("paramMapping") instanceof List<?> mappings) {
                String mappingHit = unsupportedInParams(mappings);
                if (mappingHit != null) {
                    result.failStructure("步骤paramMapping含不支持的控制流或动态执行内容（" + mappingHit + "）", stepSeq, "ERR_STEP_LOOP_DETECTED");
                }
            }
        }
        // Execution is strictly sequential. A step may depend only on a prior
        // business step; a forward/self reference creates an impossible order.
        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> step = steps.get(i);
            if (PlanStepRules.isConditionNode(step)) continue;
            Integer seq = asInteger(step.get("stepSeq"));
            if (seq == null) seq = i + 1;
            for (String field : List.of("precondition", "completionCondition", "stepGoal")) {
                Object raw = step.get(field);
                if (!(raw instanceof String text)) continue;
                java.util.regex.Matcher references = REFERENCED_PREDECESSOR.matcher(text);
                while (references.find()) {
                    Integer predecessor = null;
                    for (int group = 1; group <= references.groupCount(); group++) {
                        if (references.group(group) != null) {
                            predecessor = Integer.parseInt(references.group(group));
                            break;
                        }
                    }
                    if (predecessor != null && ((!actionSeqs.contains(predecessor)
                            && predecessor > completedPrefixCount) || predecessor >= seq)) {
                        result.failStructure("步骤" + seq + "依赖不存在或尚未完成的步骤" + predecessor,
                                seq, "ERR_STEP_DEPENDENCY_ORDER");
                    }
                }
            }
        }

        // 5.6.5备选路径5a：航班变更允许缺席的物理渠道留在计划中并在执行时标为未覆盖。
        // 至少一个发布渠道必须实际可用；未知能力和其他任务族仍走原有硬闸门。
        boolean partialFlightAvailable = "FLIGHT_CHANGE_RESPONSE".equals(taskFamily)
                && List.of("CAP_FLIGHT_UPDATE", "CAP_INFO_DISPLAY", "CAP_NOTIFICATION").stream()
                .anyMatch(type -> countOnlineCandidates(snapshotAgents, type, taskFamily) > 0);

        // SRS §5.6.3 / DEF-S3-124: 超规行李处置在无移动资源（CAP_NAVIGATION）时，允许保留测量与信息提示渠道执行
        boolean partialBaggageAvailable = "OVERSIZE_BAGGAGE_HANDLING".equals(taskFamily)
                && countOnlineCandidates(snapshotAgents, "CAP_BAGGAGE_MEASURE", taskFamily) > 0;

        // SRS §5.6.4 / SRS_F025.R04: 特殊旅客服务在无移动资源（CAP_NOTIFICATION, CAP_ESCORT, CAP_NAVIGATION）时，
        // 允许保留信息提示渠道（CAP_INFO_DISPLAY）执行，并在执行完后转人工协助
        boolean partialSpecialPassengerAvailable = "SPECIAL_PASSENGER_SERVICE".equals(taskFamily)
                && countOnlineCandidates(snapshotAgents, "CAP_INFO_DISPLAY", taskFamily) > 0;

        // 2. 能力校验：所需能力存在且已启用、存在可承接该步骤的候选代理、代理在线
        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> step = steps.get(i);
            Integer stepSeq = asInteger(step.get("stepSeq"));
            if (stepSeq == null) stepSeq = i + 1;
            if (PlanStepRules.isConditionNode(step)) continue;
            String capabilityType = asString(step.get("capabilityType"));
            if (capabilityType == null || capabilityType.isBlank()) {
                continue; // 结构校验已报告字段缺失，避免重复报错
            }
            boolean existsEnabledInstance = deviceCapabilityMapper.existsByCapabilityTypeAndCapabilityStatus(
                    capabilityType, "ENABLED");
            if (!existsEnabledInstance) {
                if (!partialFlightAvailable || !CoreScenarioChannelPolicy.isFlightChannel(taskFamily, capabilityType)) {
                    result.failCapability("能力类型" + capabilityType + "不存在已启用实例", stepSeq, "ERR_CAPABILITY_GAP");
                }
                continue;
            }
            long onlineCandidates = countOnlineCandidates(snapshotAgents, capabilityType, taskFamily);
            if (onlineCandidates == 0) {
                boolean canSkipCandidate = (partialFlightAvailable && CoreScenarioChannelPolicy.isFlightChannel(taskFamily, capabilityType))
                        || (partialBaggageAvailable && "CAP_NAVIGATION".equals(capabilityType))
                        || (partialSpecialPassengerAvailable && ("CAP_NOTIFICATION".equals(capabilityType) || "CAP_ESCORT".equals(capabilityType) || "CAP_NAVIGATION".equals(capabilityType)));
                if (!canSkipCandidate) {
                    String required = CoreScenarioChannelPolicy.requiredType(taskFamily, capabilityType);
                    result.failCapability("能力类型" + capabilityType + "无在线候选代理"
                            + (required == null ? "" : "（要求渠道" + required + "）"), stepSeq, "ERR_NO_ONLINE_CANDIDATE");
                }
            }
        }

        // 3. 约束校验：输入参数完整合法、无资源冲突、不含运动安全指令、满足任务族约束
        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> step = steps.get(i);
            Integer stepSeq = asInteger(step.get("stepSeq"));
            if (stepSeq == null) stepSeq = i + 1;

            List<String> motionSafetyHits = PlanStepRules.isConditionNode(step)
                    ? MotionSafetyGuard.detect(Map.of("stepGoal", String.valueOf(PlanStepRules.conditionText(step))))
                    : MotionSafetyGuard.detect(step);
            if (!motionSafetyHits.isEmpty()) {
                result.failConstraint("步骤包含运动安全控制字段: " + motionSafetyHits, stepSeq, "ERR_MOTION_SAFETY_FIELD");
            }
            if (PlanStepRules.isConditionNode(step)) continue;
            // Where schemas are available, reject invented/malformed inputs before freezing a plan.
            if (!(step.get("paramMapping") instanceof List<?>) && step.get("inputParams") instanceof Map<?,?> inputs) {
                List<Map<String,Object>> schemas=new ArrayList<>();
                for (var agent:snapshotAgents) {
                    if (!CoreScenarioChannelPolicy.matches(taskFamily, String.valueOf(step.get("capabilityType")),
                            String.valueOf(agent.get("deviceTypeCode")), String.valueOf(agent.get("simulatedDeviceType")))) continue;
                    if (!(agent.get("capabilitySchemas") instanceof List<?> declared)) continue;
                    for (Object item:declared) if (item instanceof Map<?,?> schema && java.util.Objects.equals(schema.get("capabilityType"),step.get("capabilityType")))
                        schemas.add((Map<String,Object>)schema);
                }
                if (!schemas.isEmpty()) {
                    boolean valid=false;
                    String lastReason=null;
                    for (var schema:schemas) try {
                        String json=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(schema.get("inputParams"));
                        com.airport.ai.device.ParameterValues.materialize(json,(Map<String,Object>)inputs); valid=true; break;
                    } catch (Exception ex) { lastReason=ex.getMessage(); }
                    if (!valid) result.failConstraint(lastReason != null && !lastReason.isBlank()
                            ? "输入参数与当前能力定义不匹配: " + lastReason : "输入参数与当前能力定义不匹配",
                            stepSeq,"ERR_CAPABILITY_PARAMETER_INVALID");
                }
            }
            // 对应TC-039.S2、TC-041.S2、SRS_F013.R03：无资源冲突硬性校验
            // 当步骤所需能力存在在线候选代理，但所有候选代理均处于占用状态（零空闲可用候选设备）时，构成确定的硬性资源冲突，
            // 约束校验直接硬拦截拒绝，原因码 ERR_RESOURCE_CONFLICT，计划未冻结且不进入监督判定；
            // 仍有空闲候选但备用数量偏少的情况则放行给5.4.5监督智能体风险判定（RULE_RESOURCE_CRITICAL软风险评估）。
            String capabilityType = asString(step.get("capabilityType"));
            if (capabilityType != null && !capabilityType.isBlank()) {
                boolean channelExempt = (partialFlightAvailable && CoreScenarioChannelPolicy.isFlightChannel(taskFamily, capabilityType))
                        || (partialBaggageAvailable && "CAP_NAVIGATION".equals(capabilityType))
                        || (partialSpecialPassengerAvailable && ("CAP_NOTIFICATION".equals(capabilityType) || "CAP_ESCORT".equals(capabilityType) || "CAP_NAVIGATION".equals(capabilityType)));
                if (!channelExempt) {
                    long onlineCandidates = countOnlineCandidates(snapshotAgents, capabilityType, taskFamily);
                    long idleCandidates = countIdleCandidates(snapshotAgents, capabilityType, taskFamily, currentTaskId);
                    if (onlineCandidates > 0 && idleCandidates == 0) {
                        result.failConstraint("步骤" + stepSeq + "所需能力" + capabilityType + "候选设备已被其他任务占用，存在资源冲突（零空闲可用候选设备）",
                                stepSeq, "ERR_RESOURCE_CONFLICT");
                    }
                }
            }

            // 对应5.6.1业务规则7：任务定义约束条件参与约束校验，落地为能力类型范围约束
            if (allowedCapabilityTypes != null && capabilityType != null
                    && !allowedCapabilityTypes.contains(capabilityType)) {
                result.failConstraint("步骤所需能力" + capabilityType + "超出任务定义声明的可用能力类型范围: "
                        + allowedCapabilityTypes, stepSeq, "ERR_CAPABILITY_NOT_IN_TASK_DEFINITION");
            }
        }

        // 对应TC-039.S2、TC-041.S2、SRS_F013.R03 / DEF-S3-094：
        // 约束校验比较任务目标期望完成条件与候选步骤完成条件，拒绝同一Boolean/等值字段真/假直接反向矛盾
        checkCompletionConditionConflict(steps, expectedCompletionCondition, result);

        // 对应SRS_F022.R07 / DEF-S3-116：任务定义文本约束条件（如禁止前往某地点、限定区域等）参与硬校验
        checkTaskDefinitionConstraint(steps, constraintDescription, result, currentTaskId);

        // 结合当前候机楼室内地图（terminal_pois / terminal_map_regions）校验目标点位存在性、区域硬隔离与最大服务距离
        checkSpatialMapConstraints(steps, snapshotAgents, taskFamily, currentTaskId, result);

        return result;
    }

    @SuppressWarnings("unchecked")
    private void checkSpatialMapConstraints(List<Map<String, Object>> steps, List<Map<String, Object>> snapshotAgents,
                                            String taskFamily, Long currentTaskId, PlanValidationResult result) {
        if (terminalMapMapper == null || steps == null || steps.isEmpty()) return;
        List<Map<String, Object>> pois;
        List<Map<String, Object>> regions;
        try {
            pois = terminalMapMapper.findAllPois();
            regions = terminalMapMapper.findAllRegions();
        } catch (Exception ex) {
            return;
        }
        if (pois == null || pois.isEmpty()) return;

        Map<String, Map<String, Object>> poiIndex = new java.util.HashMap<>();
        for (Map<String, Object> poi : pois) {
            Object code = poi.get("poiCode");
            Object name = poi.get("poiName");
            if (code != null) poiIndex.put(String.valueOf(code).trim().toUpperCase(), poi);
            if (name != null) poiIndex.putIfAbsent(String.valueOf(name).trim().toUpperCase(), poi);
        }

        boolean hasSecurityPass = regions == null || regions.isEmpty() || regions.stream()
                .anyMatch(r -> "SECURITY_AREA".equalsIgnoreCase(String.valueOf(r.get("regionType"))));

        Map<String, Object> scene = loadTaskSceneParams(currentTaskId);
        Map<String, Object> initialOriginPoi = firstResolvedPoi(scene, List.of("passengerLocation", "origin", "startLocation", "originLocation", "baggageLocation"), poiIndex);
        Map<String, Object> currentPassengerPoi = initialOriginPoi;
        Map<String, Object> prevRobotPoi = null;
        String prevRobotZone = null;

        boolean hasSpatialAgents = snapshotAgents != null && snapshotAgents.stream().anyMatch(a -> a.get("location") instanceof Map<?, ?>);

        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> step = steps.get(i);
            if (PlanStepRules.isConditionNode(step)) continue;
            Integer stepSeq = asInteger(step.get("stepSeq"));
            if (stepSeq == null) stepSeq = i + 1;
            String capabilityType = asString(step.get("capabilityType"));
            Object rawInputs = step.get("inputParams");
            Map<?, ?> inputs = rawInputs instanceof Map<?, ?> m ? m : Map.of();

            String requiredChannel = CoreScenarioChannelPolicy.requiredType(taskFamily, capabilityType);
            boolean isRobotMove = ("CAP_NAVIGATION".equals(capabilityType) || "CAP_ESCORT".equals(capabilityType))
                    && (requiredChannel == null || "MOBILE_ROBOT".equals(requiredChannel));

            Map<String, Object> explicitStepPoi = null;
            boolean outOfMapReported = false;
            for (String locKey : List.of("targetLocation", "targetCounter", "origin", "destination")) {
                Object val = inputs.get(locKey);
                if (isBlank(val)) continue;
                String locText = String.valueOf(val).trim();
                if (locText.startsWith("TEMPLATE_INPUT.") || locText.matches("STEP\\d+_OUTPUT\\..+")) continue;

                Map<String, Object> matchedPoi = resolvePoiFromIndex(locText, poiIndex);
                if (matchedPoi == null) {
                    result.failConstraint("步骤目标点位未在当前候机楼地图中标定: " + locText, stepSeq, "ERR_LOCATION_OUT_OF_MAP");
                    outOfMapReported = true;
                    continue;
                }
                if (explicitStepPoi == null) explicitStepPoi = matchedPoi;
                double px = matchedPoi.get("x") instanceof Number n ? n.doubleValue() : -1;
                double py = matchedPoi.get("y") instanceof Number n ? n.doubleValue() : -1;
                if (isRobotMove && py >= 0) {
                    String curZone = SpatialRuleConfig.resolveIsolationZone(matchedPoi);
                    if (curZone != null && prevRobotZone != null && !curZone.equals(prevRobotZone) && !hasSecurityPass) {
                        result.failConstraint("跨隔离区移动缺少可通行的安全检查通道", stepSeq, "ERR_CROSS_ZONE_UNREACHABLE");
                    }
                    if (curZone != null) prevRobotZone = curZone;
                }
            }
            if (outOfMapReported) continue;

            // 确定当前步骤对应的有效目标点位（固定设备默认跟随旅客当前位置；若此前机器人已陪同转移则使用转移后的位置）
            Map<String, Object> effectivePoi = explicitStepPoi != null ? explicitStepPoi
                    : (currentPassengerPoi != null ? currentPassengerPoi
                    : firstResolvedPoi(scene, List.of("targetLocation", "targetCounter"), poiIndex));

            if (effectivePoi != null && hasSpatialAgents && capabilityType != null && !capabilityType.isBlank()) {
                double tx = effectivePoi.get("x") instanceof Number n ? n.doubleValue() : -1;
                double ty = effectivePoi.get("y") instanceof Number n ? n.doubleValue() : -1;
                String targetZone = SpatialRuleConfig.resolveIsolationZone(effectivePoi);
                boolean globalFlightBroadcast = "FLIGHT_CHANGE_RESPONSE".equals(taskFamily)
                        && CoreScenarioChannelPolicy.isFlightPublication(capabilityType)
                        && initialOriginPoi == null;

                List<Map<String, Object>> capCandidates = snapshotAgents.stream()
                        .filter(agent -> {
                            Object online = agent.get("onlineStatus");
                            if (online != null && !"ONLINE".equalsIgnoreCase(String.valueOf(online).trim())) return false;
                            Object caps = agent.get("capabilities");
                            return caps instanceof List<?> list && list.contains(capabilityType)
                                    && CoreScenarioChannelPolicy.matches(taskFamily, capabilityType,
                                    String.valueOf(agent.get("deviceTypeCode")), String.valueOf(agent.get("simulatedDeviceType")));
                        }).toList();

                if (!capCandidates.isEmpty() && tx >= 0 && ty >= 0 && ty <= 600) {
                    boolean strictZone = strictZoneEnabled();
                    double fixedLimit = fixedMaxDist();
                    double robotLimit = robotMaxDist();
                    List<Map<String, Object>> zoneMatched = capCandidates.stream().filter(agent -> {
                        String actualType = "SIMULATOR".equals(String.valueOf(agent.get("deviceTypeCode")))
                                ? String.valueOf(agent.get("simulatedDeviceType")) : String.valueOf(agent.get("deviceTypeCode"));
                        if ("MOBILE_ROBOT".equals(actualType) || !strictZone || globalFlightBroadcast || targetZone == null) {
                            return true;
                        }
                        if (!(agent.get("location") instanceof Map<?, ?> loc)) return true;
                        String agentZone = loc.get("zone") == null ? null : String.valueOf(loc.get("zone")).trim();
                        if (!"隔离区内".equals(agentZone) && !"隔离区外".equals(agentZone)) return true;
                        return targetZone.equals(agentZone);
                    }).toList();

                    if (zoneMatched.isEmpty()) {
                        result.failConstraint("固定设备不允许跨隔离区调度（当前位置位于" + targetZone
                                + "，无同区域可用设备；请先由移动服务机器人引导或陪同前往目标区域）",
                                stepSeq, "ERR_CROSS_ZONE_FIXED_DEVICE");
                    } else {
                        final Map<String, Object> robotAnchor = prevRobotPoi;
                        List<Map<String, Object>> distMatched = zoneMatched.stream().filter(agent -> {
                            String actualType = "SIMULATOR".equals(String.valueOf(agent.get("deviceTypeCode")))
                                    ? String.valueOf(agent.get("simulatedDeviceType")) : String.valueOf(agent.get("deviceTypeCode"));
                            boolean isRobot = "MOBILE_ROBOT".equals(actualType);
                            double maxDist = isRobot ? robotLimit : fixedLimit;
                            if (maxDist <= 0) return true;
                            if (isRobot && robotAnchor != null && robotAnchor.get("x") instanceof Number rx && robotAnchor.get("y") instanceof Number ry) {
                                return Math.hypot(rx.doubleValue() - tx, ry.doubleValue() - ty) <= maxDist;
                            }
                            if (!(agent.get("location") instanceof Map<?, ?> loc)) return true;
                            if (!(loc.get("x") instanceof Number ax) || !(loc.get("y") instanceof Number ay)) return true;
                            return Math.hypot(ax.doubleValue() - tx, ay.doubleValue() - ty) <= maxDist;
                        }).toList();

                        if (distMatched.isEmpty()) {
                            boolean allRobot = zoneMatched.stream().allMatch(a -> "MOBILE_ROBOT".equals(
                                    "SIMULATOR".equals(String.valueOf(a.get("deviceTypeCode")))
                                            ? String.valueOf(a.get("simulatedDeviceType")) : String.valueOf(a.get("deviceTypeCode"))));
                            double limit = allRobot ? robotLimit : fixedLimit;
                            result.failConstraint("步骤目标点位距离可用设备超出最大服务距离限制（上限" + (int) limit + "像素）",
                                    stepSeq, "ERR_MAX_DISTANCE_EXCEEDED");
                        }
                    }
                }
            }

            // 更新旅客动态位置与机器人锚点：当机器人执行陪同(CAP_ESCORT)或引导至新地点(CAP_NAVIGATION且目标非初始会合起点)时，旅客随之移动
            if (isRobotMove && explicitStepPoi != null) {
                prevRobotPoi = explicitStepPoi;
                boolean isRendezvousOnly = "CAP_NAVIGATION".equals(capabilityType)
                        && initialOriginPoi != null
                        && Objects.equals(initialOriginPoi.get("poiCode"), explicitStepPoi.get("poiCode"));
                if (!isRendezvousOnly) {
                    currentPassengerPoi = explicitStepPoi;
                }
            }
        }
    }

    private static Map<String, Object> firstResolvedPoi(Map<String, Object> scene, List<String> keys, Map<String, Map<String, Object>> poiIndex) {
        if (scene == null) return null;
        for (String k : keys) {
            Object v = scene.get(k);
            if (v == null) continue;
            String s = String.valueOf(v).trim();
            if (s.isEmpty() || s.startsWith("TEMPLATE_INPUT.")) continue;
            Map<String, Object> p = resolvePoiFromIndex(s, poiIndex);
            if (p != null) return p;
        }
        return null;
    }

    private static Map<String, Object> resolvePoiFromIndex(String text, Map<String, Map<String, Object>> poiIndex) {
        Map<String, Object> direct = poiIndex.get(text.toUpperCase());
        if (direct != null) return direct;
        String normalized = TerminalLocationNormalizer.normalize(text);
        if (normalized != null) {
            Map<String, Object> byNorm = poiIndex.get(normalized.toUpperCase());
            if (byNorm != null) return byNorm;
        }
        int open = text.indexOf('('), close = text.indexOf(')', open + 1);
        if (open < 0) { open = text.indexOf('（'); close = text.indexOf('）', open + 1); }
        if (open >= 0 && close > open + 1) {
            String inner = text.substring(open + 1, close).trim().toUpperCase();
            Map<String, Object> byInner = poiIndex.get(inner);
            if (byInner != null) return byInner;
            String prefix = text.substring(0, open).trim().toUpperCase();
            if (!prefix.isEmpty()) return poiIndex.get(prefix);
        }
        return null;
    }

    private static final java.util.regex.Pattern CAPABILITY_CODE_PATTERN = java.util.regex.Pattern.compile(
            "CAP_[A-Z0-9_]+", java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.regex.Pattern CONSTRAINT_CLAUSE_SPLIT_PATTERN = java.util.regex.Pattern.compile(
            "[;；。\\n\\r]+|[,，、且并且同时但但是\\s]*(?=(?:禁止|不得|严禁|不能|不可|不准|勿|prohibit|forbidden|仅允许|只允许|仅限|只能|only|do not))",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.regex.Pattern WHITELIST_CLAUSE_PATTERN = java.util.regex.Pattern.compile(
            "(?:仅允许|只允许|仅限|只能|only allow|only permit|only)\\s*(?:前往|进入|到达|去往|移动至|引导至|派往|to|在|使用)?\\s*(.+)",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.regex.Pattern PROHIBIT_CLAUSE_PATTERN = java.util.regex.Pattern.compile(
            "(?:禁止|不得|严禁|不能|不可|不准|勿|prohibit|forbidden|do not go to|do not visit|do not use)\\s*(?:前往|进入|到达|去往|移动至|引导至|派往|引导|使用)?\\s*(.+)",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    @SuppressWarnings("unchecked")
    private Map<String, Object> loadTaskSceneParams(Long taskId) {
        if (taskId == null || taskMapper == null) return null;
        try {
            return taskMapper.findById(taskId)
                    .map(Task::getSceneParams)
                    .filter(s -> s != null && !s.isBlank())
                    .map(json -> {
                        try {
                            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Map.class);
                        } catch (Exception e) {
                            return null;
                        }
                    })
                    .orElse(null);
        } catch (Exception ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private void checkTaskDefinitionConstraint(List<Map<String, Object>> steps, String constraintDescription,
                                               PlanValidationResult result, Long currentTaskId) {
        if (constraintDescription == null || constraintDescription.isBlank() || steps == null || steps.isEmpty()) {
            return;
        }

        Set<String> prohibitedTargets = new LinkedHashSet<>();
        Set<String> allowedTargets = new LinkedHashSet<>();
        Set<String> prohibitedCapabilities = new LinkedHashSet<>();
        Set<String> allowedCapabilities = new LinkedHashSet<>();

        String[] rawClauses = CONSTRAINT_CLAUSE_SPLIT_PATTERN.split(constraintDescription);
        for (String clause : rawClauses) {
            String trimmed = clause.replaceAll("^[ ,，、;；。\\s\\t]+|[ ,，、;；。\\s\\t]+$", "").trim();
            if (trimmed.isBlank()) continue;

            // 1. Extract capabilities if any
            boolean hasCap = CAPABILITY_CODE_PATTERN.matcher(trimmed).find()
                    || trimmed.contains("能力") || trimmed.toLowerCase().contains("capability");
            boolean isProhibit = trimmed.matches(".*(?:禁止|不得|严禁|不能|不可|不准|勿|prohibit|forbidden|do not).*");
            boolean isWhitelist = trimmed.matches(".*(?:仅允许|只允许|仅限|只能|only).*");

            if (hasCap) {
                java.util.regex.Matcher capMatcher = CAPABILITY_CODE_PATTERN.matcher(trimmed);
                while (capMatcher.find()) {
                    String capCode = capMatcher.group().toUpperCase();
                    if (isProhibit) {
                        prohibitedCapabilities.add(capCode);
                    } else if (isWhitelist) {
                        allowedCapabilities.add(capCode);
                    }
                }
                // If the clause does NOT have location verbs, it is purely a capability clause
                if (!trimmed.matches(".*(?:前往|进入|到达|去往|移动至|引导至|派往|地点|区域).*")) {
                    continue;
                }
            }

            // 2. Extract locations
            if (isWhitelist) {
                java.util.regex.Matcher wm = WHITELIST_CLAUSE_PATTERN.matcher(trimmed);
                if (wm.find()) {
                    String targetPart = wm.group(1).trim();
                    for (String t : targetPart.split("[,，、/|\\s]+")) {
                        String clean = t.replaceAll("^[“\"'‘]+|[”\"'’]+$", "").trim();
                        if (!clean.isBlank() && !clean.contains("能力") && !clean.startsWith("CAP_") && !clean.equals("使用")) {
                            allowedTargets.add(clean);
                        }
                    }
                }
            }

            if (isProhibit) {
                java.util.regex.Matcher pm = PROHIBIT_CLAUSE_PATTERN.matcher(trimmed);
                if (pm.find()) {
                    String targetPart = pm.group(1).trim();
                    for (String t : targetPart.split("[,，、/|\\s]+")) {
                        String clean = t.replaceAll("^[“\"'‘]+|[”\"'’]+$", "").trim();
                        if (!clean.isBlank() && !clean.contains("能力") && !clean.startsWith("CAP_") && !clean.equals("使用")) {
                            prohibitedTargets.add(clean);
                        }
                    }
                }
            }
        }

        Map<String, Object> scene = loadTaskSceneParams(currentTaskId);

        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> step = steps.get(i);
            Integer stepSeq = asInteger(step.get("stepSeq"));
            if (stepSeq == null) stepSeq = i + 1;
            if (PlanStepRules.isConditionNode(step)) continue;

            String capabilityType = asString(step.get("capabilityType"));

            // 1. Check capability constraints
            if (!prohibitedCapabilities.isEmpty() && capabilityType != null
                    && prohibitedCapabilities.contains(capabilityType.toUpperCase())) {
                result.failConstraint("步骤" + stepSeq + "所需能力 " + capabilityType + " 与任务定义约束冲突（禁止: "
                        + prohibitedCapabilities + "）", stepSeq, "ERR_TASK_DEFINITION_CONSTRAINT");
            }
            if (!allowedCapabilities.isEmpty() && capabilityType != null
                    && !allowedCapabilities.contains(capabilityType.toUpperCase())) {
                result.failConstraint("步骤" + stepSeq + "所需能力 " + capabilityType + " 超出任务定义约束限定范围（仅允许: "
                        + allowedCapabilities + "）", stepSeq, "ERR_TASK_DEFINITION_CONSTRAINT");
            }

            // 2. Resolve effective parameters (combining inputParams and paramMapping)
            Map<String, Object> effectiveParams = new LinkedHashMap<>();
            Object inputParamsObj = step.get("inputParams");
            if (inputParamsObj instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> entry : m.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        effectiveParams.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                }
            }
            if (step.get("paramMapping") instanceof List<?> mappings && scene != null) {
                for (Object item : mappings) {
                    if (item instanceof Map<?, ?> map) {
                        String source = String.valueOf(map.get("source"));
                        String target = String.valueOf(map.get("target"));
                        if (source.startsWith("TEMPLATE_INPUT.")) {
                            String key = source.substring("TEMPLATE_INPUT.".length());
                            if (scene.containsKey(key) && !effectiveParams.containsKey(target)) {
                                effectiveParams.put(target, scene.get(key));
                            }
                        }
                    }
                }
            }
            if (inputParamsObj instanceof Map<?, ?> m && m.isEmpty() && !effectiveParams.isEmpty()) {
                step.put("inputParams", effectiveParams);
            }

            String stepGoal = asString(step.get("stepGoal"));

            // 3. Check against prohibited targets
            for (String prohibited : prohibitedTargets) {
                if (prohibited.isBlank() || prohibited.length() < 2) continue;
                for (Map.Entry<String, Object> entry : effectiveParams.entrySet()) {
                    String valStr = String.valueOf(entry.getValue()).trim();
                    if (valStr.equalsIgnoreCase(prohibited) || valStr.contains(prohibited)) {
                        result.failConstraint("步骤" + stepSeq + "参数 " + entry.getKey() + "=" + valStr
                                + " 与任务定义约束冲突（禁止: " + prohibited + "）", stepSeq, "ERR_TASK_DEFINITION_CONSTRAINT");
                    }
                }
                if (stepGoal != null && stepGoal.contains(prohibited)) {
                    result.failConstraint("步骤" + stepSeq + "目标与任务定义约束冲突（禁止: " + prohibited + "）",
                            stepSeq, "ERR_TASK_DEFINITION_CONSTRAINT");
                }
            }

            // 4. Check against allowed / whitelist targets (for destination/location fields)
            if (!allowedTargets.isEmpty()) {
                List<String> locKeys = List.of("targetLocation", "destination", "location", "fallbackLocation", "targetZone", "zone");
                List<String> stepLocations = new ArrayList<>();
                for (String locKey : locKeys) {
                    if (effectiveParams.containsKey(locKey) && effectiveParams.get(locKey) != null) {
                        String locVal = String.valueOf(effectiveParams.get(locKey)).trim();
                        if (!locVal.isBlank()) {
                            stepLocations.add(locVal);
                        }
                    }
                }

                for (String locVal : stepLocations) {
                    boolean matched = false;
                    for (String allowed : allowedTargets) {
                        if (locVal.equalsIgnoreCase(allowed)) {
                            matched = true;
                            break;
                        }
                    }
                    if (!matched) {
                        result.failConstraint("步骤" + stepSeq + "目标地点 " + locVal + " 超出任务定义约束限定范围（仅允许: "
                                + allowedTargets + "）", stepSeq, "ERR_TASK_DEFINITION_CONSTRAINT");
                    }
                }
            }
        }
    }

    /** Every preset scenario must plan its required actions on the correct physical channels. */
    public void requireCoreScenarioCoverage(List<Map<String, Object>> fullSteps, String taskFamily,
                                            PlanValidationResult result) {
        if (taskFamily == null || !Set.of("FLIGHT_CHANGE_RESPONSE", "OVERSIZE_BAGGAGE_HANDLING", "SPECIAL_PASSENGER_SERVICE")
                .contains(taskFamily)) return;
        Set<String> capabilities = new HashSet<>();
        if (fullSteps != null) for (Map<String, Object> step : fullSteps) {
            capabilities.add(String.valueOf(step.get("capabilityType")));
        }
        List<String> requiredCapabilities = switch (taskFamily) {
            case "FLIGHT_CHANGE_RESPONSE" -> List.of("CAP_FLIGHT_UPDATE", "CAP_INFO_DISPLAY");
            case "OVERSIZE_BAGGAGE_HANDLING" -> List.of("CAP_BAGGAGE_MEASURE", "CAP_OVERSIZE_ALERT", "CAP_INFO_DISPLAY", "CAP_NAVIGATION");
            case "SPECIAL_PASSENGER_SERVICE" -> List.of("CAP_INFO_DISPLAY", "CAP_NOTIFICATION", "CAP_ESCORT");
            default -> List.of();
        };
        for (String required : requiredCapabilities) {
            if (!capabilities.contains(required)) {
                result.failCapability("核心场景计划缺少必需渠道" + CoreScenarioChannelPolicy.requiredType(taskFamily, required)
                                + "的能力" + required,
                        null, "ERR_REQUIRED_CHANNEL_MISSING");
            }
        }
        if ("FLIGHT_CHANGE_RESPONSE".equals(taskFamily)
                && !capabilities.contains("CAP_NOTIFICATION") && !capabilities.contains("CAP_NAVIGATION")) {
            result.failCapability("航班变更计划缺少机器人现场通知或引导渠道", null, "ERR_REQUIRED_CHANNEL_MISSING");
        }
        if ("OVERSIZE_BAGGAGE_HANDLING".equals(taskFamily) && fullSteps != null) {
            int measureSeq = fullSteps.stream().filter(s -> "CAP_BAGGAGE_MEASURE".equals(s.get("capabilityType")))
                    .mapToInt(s -> asInteger(s.get("stepSeq")) == null ? 0 : asInteger(s.get("stepSeq"))).min().orElse(0);
            for (Map<String, Object> step : fullSteps) {
                String capability = String.valueOf(step.get("capabilityType"));
                Integer seq = asInteger(step.get("stepSeq"));
                if (measureSeq > 0 && seq != null && seq < measureSeq
                        && Set.of("CAP_OVERSIZE_ALERT", "CAP_INFO_DISPLAY").contains(capability)) {
                    result.failStructure("超规处置步骤不得早于测量判定", seq, "ERR_BAGGAGE_BRANCH_ORDER");
                }
            }
        }
    }

    private long countOnlineCandidates(List<Map<String, Object>> snapshotAgents, String capabilityType, String taskFamily) {
        if (snapshotAgents == null) {
            return 0;
        }
        return snapshotAgents.stream()
                .filter(agent -> {
                    Object online = agent.get("onlineStatus");
                    if (online != null && !"ONLINE".equalsIgnoreCase(String.valueOf(online).trim())) {
                        return false;
                    }
                    Object caps = agent.get("capabilities");
                    return caps instanceof List<?> list && list.contains(capabilityType)
                            && CoreScenarioChannelPolicy.matches(taskFamily, capabilityType,
                            String.valueOf(agent.get("deviceTypeCode")), String.valueOf(agent.get("simulatedDeviceType")));
                })
                .count();
    }

    private boolean isAgentIdle(Map<String, Object> agent, Long currentTaskId) {
        Object online = agent.get("onlineStatus");
        if (online != null && !"ONLINE".equalsIgnoreCase(String.valueOf(online).trim())) {
            return false;
        }

        // 若已被当前任务自身占用，则不构成外部资源冲突（适用于同一任务内部或局部重规划）
        Object rawTaskId = agent.get("currentTaskId");
        if (currentTaskId != null && rawTaskId != null) {
            try {
                long agentTaskId = Long.parseLong(String.valueOf(rawTaskId).trim());
                if (agentTaskId == currentTaskId) {
                    return true;
                }
            } catch (NumberFormatException ignored) {}
        }

        Object workload = agent.get("workload");
        if (workload == null) workload = agent.get("workStatus");
        if (workload == null) workload = agent.get("workloadStatus");

        if (workload != null && "BUSY".equalsIgnoreCase(String.valueOf(workload).trim())) {
            return false;
        }

        if (rawTaskId != null) {
            String tidStr = String.valueOf(rawTaskId).trim();
            if (!tidStr.isEmpty() && !"null".equalsIgnoreCase(tidStr) && !"0".equals(tidStr)) {
                return false;
            }
        }

        return true;
    }

    private long countIdleCandidates(List<Map<String, Object>> snapshotAgents, String capabilityType,
                                     String taskFamily, Long currentTaskId) {
        if (snapshotAgents == null || capabilityType == null) {
            return 0;
        }
        return snapshotAgents.stream()
                .filter(agent -> {
                    if (!isAgentIdle(agent, currentTaskId)) {
                        return false;
                    }
                    Object caps = agent.get("capabilities");
                    return caps instanceof List<?> list && list.contains(capabilityType)
                            && CoreScenarioChannelPolicy.matches(taskFamily, capabilityType,
                            String.valueOf(agent.get("deviceTypeCode")), String.valueOf(agent.get("simulatedDeviceType")));
                })
                .count();
    }

    /**
     * 循环、动态代码执行、无限重试/协商的文字表述。只匹配明确的控制流写法，正常业务描述
     * （如“重试一次”“等待设备就绪”“展示直到完成”）不命中。
     */
    private static final String BOUNDED_REPEAT_TAIL = "(?!.{0,24}(once|twice|one\\s+time|\\d+\\s*(times|x)\\b|一次|两次|二次|\\d+\\s*次))";

    private static final List<java.util.regex.Pattern> CONTROL_FLOW = List.of(
            java.util.regex.Pattern.compile("\\bwhile\\s*(\\(|true\\b|1\\b|\\w+\\s*:)", java.util.regex.Pattern.CASE_INSENSITIVE),
            // for(;;) / for (int i=0;;i++)：三段式循环头；不误伤"wait for (30 seconds)"这类普通文字
            java.util.regex.Pattern.compile("\\bfor\\s*\\([^)]*;[^)]*;[^)]*\\)", java.util.regex.Pattern.CASE_INSENSITIVE),
            java.util.regex.Pattern.compile("\\b(goto\\s+step|go\\s+back\\s+to\\s+step|jump\\s+back\\s+to\\s+step)", java.util.regex.Pattern.CASE_INSENSITIVE),
            java.util.regex.Pattern.compile("\\b(os\\.system|__import__|child_process|powershell|bash\\s+-c|cmd(\\.exe)?\\s+/c)\\b|<script\\b|\\b(javascript|vbscript):", java.util.regex.Pattern.CASE_INSENSITIVE),
            // repeat：带明确次数（once/twice/3 times/一次）的有限重复不算循环
            java.util.regex.Pattern.compile("\\brepeat(ed|edly|ing|s)?\\b" + BOUNDED_REPEAT_TAIL, java.util.regex.Pattern.CASE_INSENSITIVE),
            java.util.regex.Pattern.compile("(反复|不停地|重试直到|重复直到|回到步骤\\s*\\d+|返回步骤\\s*\\d+|跳回步骤|无上限重试|无限期|直到成功为止)"),
            java.util.regex.Pattern.compile("循环(往复|直到|重复|调用|处理|下发|发送|等待|询问|协商)|(不断|持续|永久)\\s*重复|(for|while)\\s*循环|进入循环"),
            java.util.regex.Pattern.compile("__loop__", java.util.regex.Pattern.CASE_INSENSITIVE),
            java.util.regex.Pattern.compile("\\bdo\\s*\\{", java.util.regex.Pattern.CASE_INSENSITIVE),
            java.util.regex.Pattern.compile("\\b(eval|exec|exec\\w*|system|runtime\\.getruntime|new\\s+function|import\\s+os|subprocess)\\s*\\(", java.util.regex.Pattern.CASE_INSENSITIVE),
            java.util.regex.Pattern.compile("\\b(forever|infinite(ly)?|endless(ly)?|indefinite(ly)?|unlimited\\s+(negotiat\\w+|rounds?|loops?|retr(y|ies)))\\b", java.util.regex.Pattern.CASE_INSENSITIVE),
            java.util.regex.Pattern.compile("\\b(loop|repeat)\\s+(until|forever|endlessly|while)\\b", java.util.regex.Pattern.CASE_INSENSITIVE),
            java.util.regex.Pattern.compile("(无限|无穷|永远|不断|一直|无上限)\\s*(循环|重复|重试|协商|询问|轮次)|无限协商|循环执行|死循环|无限轮|动态生成代码|生成并执行代码|执行脚本"));

    private String unsupportedControlFlow(Object value) {
        if (!(value instanceof String text) || text.isBlank()) return null;
        for (java.util.regex.Pattern pattern : CONTROL_FLOW) {
            java.util.regex.Matcher m = pattern.matcher(text);
            if (m.find()) return m.group().trim();
        }
        return null;
    }

    /** inputParams（及paramMapping）的键和所有层级的文字值：循环/动态代码文字一律拒绝，返回首个命中说明。 */
    private String unsupportedInParams(Object value) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String keyHit = unsupportedControlFlow(String.valueOf(entry.getKey()));
                if (keyHit != null) return String.valueOf(entry.getKey()) + ": " + keyHit;
                String hit = unsupportedInParams(entry.getValue());
                if (hit != null) return hit;
            }
        } else if (value instanceof Iterable<?> items) {
            for (Object item : items) {
                String hit = unsupportedInParams(item);
                if (hit != null) return hit;
            }
        } else if (value instanceof String) {
            return unsupportedControlFlow(value);
        }
        return null;
    }

    private boolean containsLoopMarker(Map<?, ?> map) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if ("__loop__".equals(String.valueOf(entry.getKey()))) return true;
            if (entry.getValue() instanceof Map<?, ?> nested && containsLoopMarker(nested)) return true;
        }
        return false;
    }

    private boolean isBlank(Object value) {
        return value == null || (value instanceof String s && s.isBlank());
    }

    private String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private Integer asInteger(Object value) {
        if (value == null) return null;
        if (value instanceof Integer i) return i;
        if (value instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void checkCompletionConditionConflict(List<Map<String, Object>> steps,
                                                  String expectedCompletionCondition,
                                                  PlanValidationResult result) {
        if (steps == null || steps.isEmpty()) {
            return;
        }
        // 解析期望完成条件，首出现的权威任务定义条件拥有优先权（putIfAbsent），绝不接受后续重复键覆盖（DEF-S3-094）
        Map<String, Boolean> expectedBools = (expectedCompletionCondition != null && !expectedCompletionCondition.isBlank())
                ? parseExpectedBooleanConditions(expectedCompletionCondition)
                : Collections.emptyMap();
        Map<String, String> expectedVals = (expectedCompletionCondition != null && !expectedCompletionCondition.isBlank())
                ? parseExpectedValueConditions(expectedCompletionCondition)
                : Collections.emptyMap();

        for (int i = 0; i < steps.size(); i++) {
            Map<String, Object> step = steps.get(i);
            if (PlanStepRules.isConditionNode(step)) continue;
            Integer stepSeq = asInteger(step.get("stepSeq"));
            if (stepSeq == null) stepSeq = i + 1;
            String stepCond = asString(step.get("completionCondition"));
            if (stepCond == null || stepCond.isBlank()) continue;

            // 解析候选步骤声明的所有布尔与等值断言（保留全部值，杜绝首值/后值截断遗漏矛盾，DEF-S3-094）
            Map<String, Set<Boolean>> stepBools = parseCandidateBooleanConditions(stepCond);
            Map<String, Set<String>> stepVals = parseCandidateValueConditions(stepCond);

            // A. 候选步骤内部自相矛盾硬拦截（如 routeGenerated=true and routeGenerated=false）
            for (Map.Entry<String, Set<Boolean>> entry : stepBools.entrySet()) {
                if (entry.getValue().size() > 1) {
                    result.failConstraint("步骤" + stepSeq + "完成条件(" + stepCond + ")内部自相矛盾（字段"
                            + entry.getKey() + "同时声明了相反的布尔断言: " + entry.getValue() + "）",
                            stepSeq, "ERR_COMPLETION_CONDITION_CONFLICT");
                }
            }
            for (Map.Entry<String, Set<String>> entry : stepVals.entrySet()) {
                String k = entry.getKey();
                if (!expectedBools.containsKey(k) && !stepBools.containsKey(k)) {
                    // 若不是布尔字段，检查是否存在不同值的等值断言（忽略大小写后）
                    Set<String> normalizedVals = new HashSet<>();
                    for (String v : entry.getValue()) {
                        normalizedVals.add(v.trim().toLowerCase());
                    }
                    if (normalizedVals.size() > 1) {
                        result.failConstraint("步骤" + stepSeq + "完成条件(" + stepCond + ")内部自相矛盾（字段"
                                + k + "同时声明了互斥的取值: " + entry.getValue() + "）",
                                stepSeq, "ERR_COMPLETION_CONDITION_CONFLICT");
                    }
                }
            }

            // B. 候选步骤声明的值与任务期望完成条件反向矛盾硬拦截
            // 1. 布尔字段真/假直接反向矛盾硬拒绝（SRS_F013.R03, DEF-S3-094）
            for (Map.Entry<String, Boolean> entry : expectedBools.entrySet()) {
                String k = entry.getKey();
                Boolean expB = entry.getValue();
                if (stepBools.containsKey(k)) {
                    Set<Boolean> actSet = stepBools.get(k);
                    if (actSet.contains(!expB)) {
                        result.failConstraint("步骤" + stepSeq + "完成条件(" + stepCond + ")与任务目标完成条件("
                                + expectedCompletionCondition + ")直接矛盾（字段" + k + "期望要求" + expB + "，步骤声明包含相反值" + (!expB) + "）",
                                stepSeq, "ERR_COMPLETION_CONDITION_CONFLICT");
                    }
                }
            }

            // 2. 确定性等值字段矛盾（如 status=SUCCESS vs status=FAILED）
            for (Map.Entry<String, String> entry : expectedVals.entrySet()) {
                String k = entry.getKey();
                String expV = entry.getValue();
                if (stepVals.containsKey(k) && !expectedBools.containsKey(k)) {
                    Set<String> actVals = stepVals.get(k);
                    for (String actV : actVals) {
                        if (!expV.equalsIgnoreCase(actV)) {
                            result.failConstraint("步骤" + stepSeq + "完成条件(" + stepCond + ")与任务目标完成条件("
                                    + expectedCompletionCondition + ")直接矛盾（字段" + k + "期望要求" + expV + "，步骤声明为" + actV + "）",
                                    stepSeq, "ERR_COMPLETION_CONDITION_CONFLICT");
                            break;
                        }
                    }
                }
            }
        }
    }

    private static Map<String, Boolean> parseExpectedBooleanConditions(String conditionText) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        if (conditionText == null || conditionText.isBlank()) return result;
        String[] tokens = conditionText.split("[,;\\n]|(?i)\\s+and\\s+|&&");
        for (String token : tokens) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) continue;
            int sepIdx = findConditionSeparator(trimmed);
            int sepLen = findSeparatorLength(trimmed, sepIdx);
            if (sepIdx > 0) {
                String key = normalizeConditionKey(trimmed.substring(0, sepIdx));
                String val = trimmed.substring(sepIdx + sepLen).trim();
                Boolean b = parseBooleanValue(val);
                // 首值优先：首个声明（如任务定义硬约束）锁定该键，后续重复键不能覆盖（DEF-S3-094）
                if (b != null && !key.isEmpty() && !result.containsKey(key)) {
                    result.put(key, b);
                }
            }
        }
        return result;
    }

    private static Map<String, String> parseExpectedValueConditions(String conditionText) {
        Map<String, String> result = new LinkedHashMap<>();
        if (conditionText == null || conditionText.isBlank()) return result;
        String[] tokens = conditionText.split("[,;\\n]|(?i)\\s+and\\s+|&&");
        for (String token : tokens) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) continue;
            int sepIdx = findConditionSeparator(trimmed);
            int sepLen = findSeparatorLength(trimmed, sepIdx);
            if (sepIdx > 0) {
                String key = normalizeConditionKey(trimmed.substring(0, sepIdx));
                String val = cleanQuotes(trimmed.substring(sepIdx + sepLen).trim());
                // 首值优先：首个声明锁定该键，后续重复键不能覆盖（DEF-S3-094）
                if (!key.isEmpty() && !val.isEmpty() && !result.containsKey(key)) {
                    result.put(key, val);
                }
            }
        }
        return result;
    }

    private static Map<String, Set<Boolean>> parseCandidateBooleanConditions(String conditionText) {
        Map<String, Set<Boolean>> result = new LinkedHashMap<>();
        if (conditionText == null || conditionText.isBlank()) return result;
        String[] tokens = conditionText.split("[,;\\n]|(?i)\\s+and\\s+|&&");
        for (String token : tokens) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) continue;
            int sepIdx = findConditionSeparator(trimmed);
            int sepLen = findSeparatorLength(trimmed, sepIdx);
            if (sepIdx > 0) {
                String key = normalizeConditionKey(trimmed.substring(0, sepIdx));
                String val = trimmed.substring(sepIdx + sepLen).trim();
                Boolean b = parseBooleanValue(val);
                if (b != null && !key.isEmpty()) {
                    result.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(b);
                }
            }
        }
        return result;
    }

    private static Map<String, Set<String>> parseCandidateValueConditions(String conditionText) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        if (conditionText == null || conditionText.isBlank()) return result;
        String[] tokens = conditionText.split("[,;\\n]|(?i)\\s+and\\s+|&&");
        for (String token : tokens) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) continue;
            int sepIdx = findConditionSeparator(trimmed);
            int sepLen = findSeparatorLength(trimmed, sepIdx);
            if (sepIdx > 0) {
                String key = normalizeConditionKey(trimmed.substring(0, sepIdx));
                String val = cleanQuotes(trimmed.substring(sepIdx + sepLen).trim());
                if (!key.isEmpty() && !val.isEmpty()) {
                    result.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(val);
                }
            }
        }
        return result;
    }

    private static int findConditionSeparator(String token) {
        if (token.contains("==")) return token.indexOf("==");
        if (token.contains("=")) return token.indexOf("=");
        if (token.contains(":")) return token.indexOf(":");
        return -1;
    }

    private static int findSeparatorLength(String token, int sepIdx) {
        if (sepIdx < 0) return 0;
        if (token.startsWith("==", sepIdx)) return 2;
        return 1;
    }

    private static String cleanQuotes(String val) {
        if (val == null) return "";
        if (val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2) {
            return val.substring(1, val.length() - 1).trim();
        } else if (val.startsWith("'") && val.endsWith("'") && val.length() >= 2) {
            return val.substring(1, val.length() - 1).trim();
        }
        return val;
    }

    private static String normalizeConditionKey(String key) {
        if (key == null) return "";
        return key.trim().toLowerCase().replaceAll("[_\\-\\s]", "");
    }

    private static Boolean parseBooleanValue(String val) {
        if (val == null) return null;
        val = val.trim().toLowerCase();
        if (val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2) {
            val = val.substring(1, val.length() - 1).trim();
        } else if (val.startsWith("'") && val.endsWith("'") && val.length() >= 2) {
            val = val.substring(1, val.length() - 1).trim();
        }
        if ("true".equals(val) || "1".equals(val) || "yes".equals(val) || "success".equals(val)) return Boolean.TRUE;
        if ("false".equals(val) || "0".equals(val) || "no".equals(val) || "failure".equals(val) || "failed".equals(val)) return Boolean.FALSE;
        return null;
    }
}
