package com.airport.ai.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class StepParameterResolver {
    private final TaskMapper tasks;
    private final TaskStepAssignmentMapper assignments;
    private final ObjectMapper mapper;
    public StepParameterResolver(TaskMapper tasks, TaskStepAssignmentMapper assignments, ObjectMapper mapper) {
        this.tasks = tasks; this.assignments = assignments; this.mapper = mapper;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> resolve(Long taskId, Long versionId, Map<String, Object> step) {
        try {
            if (!(step.get("paramMapping") instanceof List<?> mappings)) {
                Map<String, Object> raw = step.get("inputParams") instanceof Map<?, ?> map
                        ? new LinkedHashMap<>((Map<String, Object>) map)
                        : new LinkedHashMap<>();
                enrichOversizeAlertBaggageInfo(versionId, step, raw);
                return raw;
            }
            Task task = tasks.findById(taskId).orElseThrow();
            Map<String, Object> scene = mapper.readValue(task.getSceneParams(), Map.class);
            Map<String, Object> result = new LinkedHashMap<>();
            for (Object item : mappings) {
                Map<String, Object> mapping = (Map<String, Object>) item;
                String source = String.valueOf(mapping.get("source"));
                Object value;
                if (source.startsWith("TEMPLATE_INPUT.")) {
                    value = scene.get(source.substring("TEMPLATE_INPUT.".length()));
                } else if (source.matches("STEP\\d+_OUTPUT\\..+")) {
                    int marker = source.indexOf("_OUTPUT.");
                    int seq = Integer.parseInt(source.substring(4, marker));
                    if (seq >= ((Number)step.get("stepSeq")).intValue()) throw new IllegalArgumentException("参数映射不能引用当前或后续步骤");
                    TaskStepAssignment previous = assignments.findByPlanVersionIdAndStepSeq(versionId, seq).orElseThrow();
                    if (!"COMPLETED".equals(previous.getStepStatus())) throw new IllegalArgumentException("映射来源步骤尚未完成");
                    Map<String, Object> output = mapper.readValue(previous.getOutputParams(), Map.class);
                    value = output.get(source.substring(marker + "_OUTPUT.".length()));
                } else throw new IllegalArgumentException("不支持的参数映射来源");
                if (value == null) throw new IllegalArgumentException("参数映射来源缺失: " + source);
                result.put(String.valueOf(mapping.get("target")), value);
            }
            return result;
        } catch (IllegalArgumentException ex) { throw ex; }
        catch (Exception ex) { throw new IllegalArgumentException("步骤参数映射失败", ex); }
    }

    /**
     * 自主规划模式下，CAP_OVERSIZE_ALERT 步骤在计划生成时尚未拿到前序步骤的实测数据，
     * 模型可能生成不完整的占位 baggageInfo（缺 length/width/height/weight）。
     * 实际下发前自动从同版本前序已完成的 CAP_BAGGAGE_MEASURE 步骤输出中回填真实测量结果。
     */
    @SuppressWarnings("unchecked")
    private void enrichOversizeAlertBaggageInfo(Long versionId, Map<String, Object> step, Map<String, Object> params) {
        if (versionId == null || step == null || !"CAP_OVERSIZE_ALERT".equals(step.get("capabilityType"))) {
            return;
        }
        if (hasValidNumericBaggageInfo(params.get("baggageInfo"))) {
            return;
        }
        Integer currentSeq = step.get("stepSeq") instanceof Number n ? n.intValue() : null;
        List<TaskStepAssignment> prior = assignments.findByPlanVersionIdOrderByStepSeqAsc(versionId);
        if (prior == null || prior.isEmpty()) return;
        for (int i = prior.size() - 1; i >= 0; i--) {
            TaskStepAssignment a = prior.get(i);
            if (!"COMPLETED".equals(a.getStepStatus()) || a.getOutputParams() == null || a.getOutputParams().isBlank()) {
                continue;
            }
            if (currentSeq != null && a.getStepSeq() != null && a.getStepSeq() >= currentSeq) {
                continue;
            }
            try {
                Map<String, Object> out = mapper.readValue(a.getOutputParams(), Map.class);
                if (out == null) continue;
                Object measuredBaggageInfo = out.get("baggageInfo");
                if (hasValidNumericBaggageInfo(measuredBaggageInfo)) {
                    params.put("baggageInfo", measuredBaggageInfo instanceof String s ? s : mapper.writeValueAsString(measuredBaggageInfo));
                    return;
                }
                if (hasValidNumericBaggageInfo(out)) {
                    params.put("baggageInfo", mapper.writeValueAsString(out));
                    return;
                }
            } catch (Exception ignored) {
                // Skip non-JSON or unrelated step output
            }
        }
    }

    @SuppressWarnings("unchecked")
    private boolean hasValidNumericBaggageInfo(Object candidate) {
        if (candidate == null) return false;
        Map<?, ?> map = null;
        if (candidate instanceof Map<?, ?> m) {
            map = m;
        } else if (candidate instanceof String s && !s.isBlank()) {
            try {
                Object parsed = mapper.readValue(s, Object.class);
                if (parsed instanceof Map<?, ?> m) map = m;
            } catch (Exception ignored) {
                return false;
            }
        }
        if (map == null) return false;
        for (String field : List.of("length", "width", "height", "weight")) {
            Object v = map.get(field);
            if (!(v instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() < 0) {
                return false;
            }
        }
        return true;
    }
}
