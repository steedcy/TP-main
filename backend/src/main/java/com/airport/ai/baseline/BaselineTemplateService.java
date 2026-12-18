package com.airport.ai.baseline;

import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.baseline.dto.CreateBaselineTemplateRequest;
import com.airport.ai.baseline.dto.ParamMapping;
import com.airport.ai.baseline.dto.TemplateStep;
import com.airport.ai.baseline.dto.UpdateBaselineTemplateRequest;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.device.DeviceCapabilityMapper;
import com.airport.ai.devicetype.dto.ParamDefinition;
import com.airport.ai.taskdef.TaskDefinitionService;
import com.airport.ai.task.MotionSafetyGuard;
import com.airport.ai.task.PlanVersionMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 对应5.3.1基线服务模板定义 + 5.4.6高风险基线降级匹配
 */
@Service
public class BaselineTemplateService {

    private static final int MAX_STEPS = 5;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final BaselineTemplateMapper mapper;
    private final DeviceCapabilityMapper deviceCapabilityMapper;
    private final OperationLogService operationLogService;
    private final TaskDefinitionService taskDefinitionService;
    private final PlanVersionMapper planVersionMapper;

    public BaselineTemplateService(BaselineTemplateMapper mapper,
                                    DeviceCapabilityMapper deviceCapabilityMapper,
                                    OperationLogService operationLogService,
                                    TaskDefinitionService taskDefinitionService) {
        this(mapper, deviceCapabilityMapper, operationLogService, taskDefinitionService, null);
    }

    @Autowired
    public BaselineTemplateService(BaselineTemplateMapper mapper,
                                    DeviceCapabilityMapper deviceCapabilityMapper,
                                    OperationLogService operationLogService,
                                    TaskDefinitionService taskDefinitionService,
                                    PlanVersionMapper planVersionMapper) {
        this.mapper = mapper;
        this.deviceCapabilityMapper = deviceCapabilityMapper;
        this.operationLogService = operationLogService;
        this.taskDefinitionService = taskDefinitionService;
        this.planVersionMapper = planVersionMapper;
    }

    public List<BaselineTemplate> listAll() {
        return mapper.findAll();
    }

    public BaselineTemplate get(Long templateId) {
        return mapper.findById(templateId)
                .orElseThrow(() -> new BusinessException(ErrorCode.BASELINE_TEMPLATE_NOT_FOUND));
    }

    /**
     * 静态校验通过后保存为草稿（对应5.3.1业务规则3、异常路径4a-4d）。
     * 校验顺序：名称唯一 -> 步骤数≤5 -> 步骤所需能力已启用 -> 参数映射来源合法。
     */
    @Transactional
    public BaselineTemplate create(CreateBaselineTemplateRequest request, User operator) {
        String sanitizedTemplateName = com.airport.ai.common.XssSanitizer.escapeHtml(request.getTemplateName());
        if (mapper.existsByTemplateName(sanitizedTemplateName) || mapper.existsByTemplateName(request.getTemplateName())) {
            throw new BusinessException(ErrorCode.TEMPLATE_NAME_TAKEN);
        }
        // 对应5.6.1联动：模板意图须为已存在的任务定义编码，取代此前硬编码4值枚举@Pattern，
        // 使扩展任务族也能配置对应的降级基线模板
        if (taskDefinitionService.findByCode(request.getTemplateIntent()).isEmpty()) {
            throw new BusinessException(ErrorCode.TASK_FAMILY_INVALID,
                    "模板意图不是已存在的任务定义编码: " + request.getTemplateIntent());
        }
        validateSteps(request.getSteps(), request.getInputParams());

        BaselineTemplate template = new BaselineTemplate();
        template.setTemplateName(sanitizedTemplateName);
        template.setTaskFamily(request.getTemplateIntent());
        template.setIsPreset(false);
        template.setInputParams(toJson(request.getInputParams()));
        template.setSteps(toJson(assignStepSeq(request.getSteps())));
        template.setTemplateVersion("V1.0");
        template.setUpdatedBy(operator.getUsername());
        mapper.insert(template);

        Map<String, Object> createDetail = new LinkedHashMap<>();
        createDetail.put("action", "CREATE");
        createDetail.put("before", null);
        createDetail.put("after", templateSummary(template));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "BASELINE_TEMPLATE_CREATE", template.getTemplateName(), "SUCCESS", null, createDetail);
        return template;
    }

    /**
     * 修改模板：已启用模板被修改时生成新版本，原版本仍供执行中任务使用（对应业务规则7）；
     * 修改后需重新静态校验，且原试运行结论不继承至新版本（对应5.3.2业务规则6），
     * 故状态统一回退为DRAFT，需重新试运行方可再次启用。
     */
    @Transactional
    public BaselineTemplate update(Long templateId, UpdateBaselineTemplateRequest request, User operator) {
        BaselineTemplate template = get(templateId);
        validateSteps(request.getSteps(), request.getInputParams());
        Map<String, Object> before = templateSummary(template);

        template.setInputParams(toJson(request.getInputParams()));
        template.setSteps(toJson(assignStepSeq(request.getSteps())));
        template.setTemplateStatus("DRAFT");
        template.setUpdatedBy(operator.getUsername());
        template.setUpdatedAt(LocalDateTime.now());
        // Draft edits must also invalidate trials already running against an earlier configuration.
        template.setTemplateVersion(nextVersion(template.getTemplateVersion()));
        mapper.update(template);

        Map<String, Object> updateDetail = new LinkedHashMap<>();
        updateDetail.put("action", "UPDATE");
        updateDetail.put("before", before);
        updateDetail.put("after", templateSummary(template));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "BASELINE_TEMPLATE_UPDATE", template.getTemplateName(), "SUCCESS", null, updateDetail);
        return template;
    }

    /**
     * 前序步骤引用核对：来源步骤所需能力类型下，已启用能力的输出参数里必须有该名称；
     * 若来源输出与目标输入的类型都明确且不兼容（Integer可赋给Double）则拒绝。
     * 来源能力类型暂无已启用实例时不在此判断（能力缺口已由前面的校验给出）。返回null表示通过。
     */
    private String checkStepOutputReference(TemplateStep source, String outputName,
                                            TemplateStep target, ParamMapping mapping) {
        List<com.airport.ai.device.DeviceCapability> producers =
                deviceCapabilityMapper.findEnabledByCapabilityType(source.getCapabilityType());
        if (producers == null || producers.isEmpty()) return null;
        Set<String> sourceTypes = new HashSet<>();
        boolean found = false;
        for (com.airport.ai.device.DeviceCapability c : producers) {
            for (ParamDefinition out : readParams(c.getOutputParams())) {
                if (outputName.equals(out.getName())) {
                    found = true;
                    if (out.getType() != null) sourceTypes.add(out.getType());
                }
            }
        }
        if (!found) {
            return "引用的前序步骤能力" + source.getCapabilityType() + "没有输出参数: " + outputName;
        }
        Set<String> targetTypes = new HashSet<>();
        for (com.airport.ai.device.DeviceCapability c : deviceCapabilityMapper.findEnabledByCapabilityType(target.getCapabilityType())) {
            for (ParamDefinition in : readParams(c.getInputParams())) {
                if (mapping.getTarget().equals(in.getName()) && in.getType() != null) targetTypes.add(in.getType());
            }
        }
        if (sourceTypes.size() == 1 && targetTypes.size() == 1) {
            String from = sourceTypes.iterator().next();
            String to = targetTypes.iterator().next();
            boolean compatible = from.equals(to) || ("Integer".equals(from) && "Double".equals(to));
            if (!compatible) {
                return "类型不匹配: 输出" + outputName + "为" + from + "，目标输入" + mapping.getTarget() + "为" + to;
            }
        }
        return null;
    }

    private List<ParamDefinition> readParams(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return MAPPER.readValue(json,
                    MAPPER.getTypeFactory().constructCollectionType(List.class, ParamDefinition.class));
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 校验步骤所需能力已启用、参数映射来源合法，失败时抛出携带详细缺口清单的异常 */
    private void validateSteps(List<TemplateStep> steps, List<ParamDefinition> inputParams) {
        if (steps.size() > MAX_STEPS) {
            throw new BusinessException(ErrorCode.TEMPLATE_STEP_LIMIT_EXCEEDED);
        }

        List<String> capabilityGaps = steps.stream()
                .map(TemplateStep::getCapabilityType)
                .distinct()
                .filter(cap -> !deviceCapabilityMapper.existsByCapabilityTypeAndCapabilityStatus(cap, "ENABLED"))
                .collect(Collectors.toList());
        if (!capabilityGaps.isEmpty()) {
            throw new BusinessException(ErrorCode.TEMPLATE_CAPABILITY_GAP, "以下能力类型未存在已启用实例: " + capabilityGaps);
        }

        Set<String> definedInputs = inputParams.stream().map(ParamDefinition::getName).collect(Collectors.toSet());
        Set<String> requiredInputs = inputParams.stream()
                .filter(p -> Boolean.TRUE.equals(p.getRequired()))
                .map(ParamDefinition::getName)
                .collect(Collectors.toSet());
        Set<String> suppliedByMapping = new HashSet<>();

        List<String> mappingErrors = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            TemplateStep step = steps.get(i);
            int stepSeq = i + 1;
            Map<String, Object> safetyCheck = new LinkedHashMap<>();
            safetyCheck.put("capabilityType", step.getCapabilityType());
            safetyCheck.put("completionCondition", step.getCompletionCondition());
            Map<String, Object> mappedInputs = new LinkedHashMap<>();
            for (ParamMapping mapping : step.getParamMapping()) {
                mappedInputs.put(mapping.getTarget(), mapping.getSource());
            }
            safetyCheck.put("inputParams", mappedInputs);
            List<String> safetyHits = MotionSafetyGuard.detect(safetyCheck);
            if (!safetyHits.isEmpty()) {
                mappingErrors.add("步骤" + stepSeq + "参数映射含运动安全控制字段: " + safetyHits);
            }
            for (ParamMapping mapping : step.getParamMapping()) {
                String source = mapping.getSource();
                if (source.startsWith("TEMPLATE_INPUT.")) {
                    String paramName = source.substring("TEMPLATE_INPUT.".length());
                    if (!definedInputs.contains(paramName)) {
                        mappingErrors.add("步骤" + stepSeq + "参数映射引用未定义的模板输入参数: " + paramName);
                    } else {
                        suppliedByMapping.add(paramName);
                    }
                } else if (source.matches("STEP\\d+_OUTPUT\\..+")) {
                    int refStepSeq = Integer.parseInt(source.substring(4, source.indexOf("_OUTPUT")));
                    if (refStepSeq >= stepSeq || refStepSeq < 1) {
                        mappingErrors.add("步骤" + stepSeq + "参数映射引用了非前序步骤的输出: " + source);
                    } else {
                        // 前序步骤必须真有该输出，且类型与目标输入兼容（DEF-S3-025、R03/R05）
                        String outputName = source.substring(source.indexOf("_OUTPUT.") + "_OUTPUT.".length());
                        String problem = checkStepOutputReference(steps.get(refStepSeq - 1), outputName, step, mapping);
                        if (problem != null) {
                            mappingErrors.add("步骤" + stepSeq + "参数映射" + source + problem);
                        }
                    }
                } else {
                    mappingErrors.add("步骤" + stepSeq + "参数映射来源格式非法（须为TEMPLATE_INPUT.*或STEP{n}_OUTPUT.*): " + source);
                }
            }
        }
        // 必填模板输入参数须至少被一处参数映射引用，否则视为"无来源"（对应业务规则5异常路径4d）
        requiredInputs.stream()
                .filter(p -> !suppliedByMapping.contains(p))
                .forEach(p -> mappingErrors.add("必填模板输入参数无步骤映射来源: " + p));

        if (!mappingErrors.isEmpty()) {
            throw new BusinessException(ErrorCode.TEMPLATE_PARAM_MAPPING_INVALID, mappingErrors.toString());
        }
    }

    private List<TemplateStep> assignStepSeq(List<TemplateStep> steps) {
        for (int i = 0; i < steps.size(); i++) {
            steps.get(i).setStepSeq(i + 1);
        }
        return steps;
    }

    /** 仅试运行成功的模板版本可启用（对应5.3.2业务规则4、异常路径5b） */
    @Transactional
    public BaselineTemplate enable(Long templateId, User operator) {
        BaselineTemplate template = get(templateId);
        if (!"DRY_RUN_PASSED".equals(template.getTemplateStatus())) {
            throw new BusinessException(ErrorCode.TEMPLATE_NOT_DRY_RUN_PASSED);
        }
        String beforeStatus = template.getTemplateStatus();
        template.setTemplateStatus("ENABLED");
        template.setUpdatedAt(LocalDateTime.now());
        mapper.update(template);
        Map<String, Object> enableDetail = new LinkedHashMap<>();
        enableDetail.put("action", "ENABLE");
        enableDetail.put("before", Map.of("templateStatus", beforeStatus == null ? "" : beforeStatus,
                "templateVersion", template.getTemplateVersion() == null ? "" : template.getTemplateVersion()));
        enableDetail.put("after", Map.of("templateStatus", "ENABLED",
                "templateVersion", template.getTemplateVersion() == null ? "" : template.getTemplateVersion()));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "BASELINE_TEMPLATE_ENABLE", template.getTemplateName(), "SUCCESS", null, enableDetail);
        return template;
    }

    /** 停用模板：退出降级可选集合（对应备选路径5b） */
    @Transactional
    public void disable(Long templateId, User operator) {
        BaselineTemplate template = get(templateId);
        String beforeStatus = template.getTemplateStatus();
        template.setTemplateStatus("DISABLED");
        template.setUpdatedAt(LocalDateTime.now());
        mapper.update(template);
        Map<String, Object> disableDetail = new LinkedHashMap<>();
        disableDetail.put("action", "DISABLE");
        disableDetail.put("before", Map.of("templateStatus", beforeStatus == null ? "" : beforeStatus,
                "templateVersion", template.getTemplateVersion() == null ? "" : template.getTemplateVersion()));
        disableDetail.put("after", Map.of("templateStatus", "DISABLED",
                "templateVersion", template.getTemplateVersion() == null ? "" : template.getTemplateVersion()));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "BASELINE_TEMPLATE_DISABLE", template.getTemplateName(), "SUCCESS", null, disableDetail);
    }

    @Transactional
    public void delete(Long templateId, User operator) {
        BaselineTemplate template = get(templateId);
        if (Boolean.TRUE.equals(template.getIsPreset())) {
            throw new BusinessException(ErrorCode.PRESET_TEMPLATE_CANNOT_DELETE);
        }
        if ("ENABLED".equals(template.getTemplateStatus())) {
            throw new BusinessException(ErrorCode.ENABLED_TEMPLATE_CANNOT_DELETE);
        }
        if (planVersionMapper != null && planVersionMapper.countByBaselineTemplateId(template.getId()) > 0) {
            throw new BusinessException(ErrorCode.TEMPLATE_IN_USE);
        }
        Map<String, Object> before = templateSummary(template);
        mapper.deleteById(template.getId());
        Map<String, Object> deleteDetail = new LinkedHashMap<>();
        deleteDetail.put("action", "DELETE");
        deleteDetail.put("before", before);
        deleteDetail.put("after", null);
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "BASELINE_TEMPLATE_DELETE", template.getTemplateName(), "SUCCESS", null, deleteDetail);
    }

    private Map<String, Object> templateSummary(BaselineTemplate t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("templateName", t.getTemplateName());
        m.put("taskFamily", t.getTaskFamily());
        m.put("templateVersion", t.getTemplateVersion());
        m.put("templateStatus", t.getTemplateStatus());
        m.put("stepCount", safeStepCount(t.getSteps()));
        m.put("inputParams", t.getInputParams());
        m.put("steps", t.getSteps());
        return m;
    }

    private int safeStepCount(String stepsJson) {
        try {
            return fromJsonSteps(stepsJson).size();
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 匹配优先级：任务族精确匹配 > 步骤数少优先 > 最近试运行通过优先（对应5.4.6业务规则7，SRS_F015.R07）。
     * "最近试运行通过优先"按真实绑定的试运行成功时间（DRY_RUN_SUCCEEDED）倒序：
     * 避免使用updated_at导致启用/停用等配置更新误冒充试运行通过时间（DEF-S3-097）。
     * 选择依据同步写入事件时间线。
     */
    public Optional<BaselineTemplate> matchForDowngrade(String taskFamily) {
        if (taskFamily == null || taskFamily.isBlank()) return Optional.empty();
        List<BaselineTemplate> allEnabled = mapper.findAll().stream()
                .filter(t -> "ENABLED".equals(t.getTemplateStatus()))
                .toList();

        return allEnabled.stream()
                .filter(t -> matchRank(taskFamily, t.getTaskFamily()) > 0)
                .sorted(Comparator
                        .comparingInt((BaselineTemplate t) -> matchRank(taskFamily, t.getTaskFamily()))
                        .thenComparingInt((BaselineTemplate t) -> fromJsonSteps(t.getSteps()).size())
                        .thenComparing(this::getTrialPassedTime, Comparator.reverseOrder())
                        .thenComparing(BaselineTemplate::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .findFirst();
    }

    public LocalDateTime getTrialPassedTime(BaselineTemplate template) {
        if (template == null) return LocalDateTime.MIN;
        if (template.getLastDryRunPassedAt() != null) {
            return template.getLastDryRunPassedAt();
        }
        if (template.getId() != null && mapper != null) {
            try {
                LocalDateTime dbTime = mapper.findLatestDryRunPassedTime(template.getId(), template.getTemplateVersion());
                if (dbTime != null) {
                    template.setLastDryRunPassedAt(dbTime);
                    return dbTime;
                }
            } catch (Exception ignored) {
                // In non-DB unit tests or if table doesn't have events
            }
        }
        return LocalDateTime.MIN;
    }

    public int matchRank(String targetFamily, String templateFamily) {
        if (targetFamily == null || templateFamily == null) return -1;
        if (targetFamily.equalsIgnoreCase(templateFamily)) {
            return 1; // 精确任务族匹配优先
        }
        String tfUpper = targetFamily.toUpperCase();
        String tplUpper = templateFamily.toUpperCase();
        if ("COMMON".equals(tplUpper) || "GENERAL".equals(tplUpper) || "ALL".equals(tplUpper) || "*".equals(tplUpper)) {
            return 2; // 通用任务族非精确匹配
        }
        if (tfUpper.startsWith(tplUpper) || tplUpper.startsWith(tfUpper)) {
            return 2; // 前缀非精确匹配
        }
        if ("EXTENDED".equals(tplUpper)) {
            return 2; // 扩展任务族非精确匹配
        }
        return -1;
    }

    public String formatSelectionBasis(BaselineTemplate template, String taskFamily) {
        if (template == null) return "";
        int rank = matchRank(taskFamily, template.getTaskFamily());
        int steps = fromJsonSteps(template.getSteps()).size();
        String matchType = rank == 1 ? "任务族精确匹配(" + taskFamily + ")" : "任务族非精确匹配(" + template.getTaskFamily() + ")";
        LocalDateTime trialTime = getTrialPassedTime(template);
        String timeStr = trialTime != null && !trialTime.equals(LocalDateTime.MIN) ? trialTime.toString() : "未知";
        return String.format("选择依据: [%s, 步骤数%d步少优先, 最近试运行通过时间%s优先]", matchType, steps, timeStr);
    }

    private String nextVersion(String current) {
        try {
            String[] parts = current.replace("V", "").split("\\.");
            int major = Integer.parseInt(parts[0]);
            int minor = Integer.parseInt(parts[1]);
            return "V" + major + "." + (minor + 1);
        } catch (Exception e) {
            return "V1.1";
        }
    }

    private String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.TEMPLATE_PARAM_MAPPING_INVALID, "序列化失败: " + e.getMessage());
        }
    }

    /** steps为JSON字符串（entity.getSteps()），此处反序列化仅用于读取步骤数等只读用途 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> fromJsonSteps(String stepsJson) {
        if (stepsJson == null || stepsJson.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return MAPPER.readValue(stepsJson, List.class);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.TEMPLATE_PARAM_MAPPING_INVALID, "反序列化失败: " + e.getMessage());
        }
    }
}
