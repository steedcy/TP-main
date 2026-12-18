package com.airport.ai.task;

import com.airport.ai.baseline.BaselineTemplateService;
import com.airport.ai.demo.DemoDataset;
import com.airport.ai.device.DeviceCapabilityMapper;
import com.airport.ai.event.TaskEventService;
import com.airport.ai.planning.PlanningModelService;
import com.airport.ai.planning.PlanningRequest;
import com.airport.ai.planning.PlanningResponse;
import com.airport.ai.risk.RiskAssessmentResult;
import com.airport.ai.risk.RiskAssessmentService;
import com.airport.ai.taskdef.TaskDefinition;
import com.airport.ai.taskdef.TaskDefinitionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Round 9（JSAICCSKCX-156 / BL-013 / SRS V2.0.1）：
 * 通用任务（GENERAL_SERVICE）更名、单/多设备开放式任务校验、参数失败详情、
 * 1 次受控纠偏重试及无基线模板失败落入 PENDING_MANUAL 验证。
 */
class GeneralServiceRound9Test {

    private static final List<String> ALL_SEVEN_CAPS = List.of(
            "CAP_INFO_DISPLAY", "CAP_BAGGAGE_MEASURE", "CAP_OVERSIZE_ALERT",
            "CAP_FLIGHT_UPDATE", "CAP_NAVIGATION", "CAP_ESCORT", "CAP_NOTIFICATION"
    );

    private static Map<String, Object> agentWithSchema(String deviceType, String capType, List<Map<String, Object>> inputParams) {
        return Map.of(
                "agentId", "AGT-" + deviceType + "-" + capType,
                "deviceTypeCode", deviceType,
                "onlineStatus", "ONLINE",
                "workload", "IDLE",
                "capabilities", List.of(capType),
                "capabilitySchemas", List.of(Map.of("capabilityType", capType, "inputParams", inputParams))
        );
    }

    private static Map<String, Object> step(int seq, String capType, String goal, Map<String, Object> inputParams) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("stepSeq", seq);
        s.put("stepGoal", goal);
        s.put("capabilityType", capType);
        s.put("inputParams", new LinkedHashMap<>(inputParams));
        s.put("precondition", seq == 1 ? "候选设备在线且空闲" : "前置步骤" + (seq - 1) + "已完成");
        s.put("completionCondition", "设备返回执行成功");
        s.put("failureHandling", "重试一次或转人工处理");
        return s;
    }

    private static TaskDefinition generalDefinition() {
        TaskDefinition def = new TaskDefinition();
        def.setDefinitionCode("GENERAL_SERVICE");
        def.setTaskName("通用任务");
        def.setAvailableCapabilityTypes("[\"CAP_INFO_DISPLAY\",\"CAP_BAGGAGE_MEASURE\",\"CAP_OVERSIZE_ALERT\",\"CAP_FLIGHT_UPDATE\",\"CAP_NAVIGATION\",\"CAP_ESCORT\",\"CAP_NOTIFICATION\"]");
        def.setConstraintDescription("禁止进入西侧商铺及设施区(REG_SHOP_BLOCK_W)和东侧商铺及设施区(REG_SHOP_BLOCK_E)");
        def.setCompletionCondition("任务目标已完成");
        return def;
    }

    @Test
    void scenariosAndMigrationRenameGeneralServiceAndKeepThreeBaselines() throws Exception {
        DemoDataset dataset = new DemoDataset(new ObjectMapper());
        assertEquals(3, dataset.baselines().size(), "保持仅 3 套预置基线模板，GENERAL_SERVICE 暂不设基线模板");
        for (JsonNode baseline : dataset.baselines()) {
            assertNotEquals("GENERAL_SERVICE", baseline.path("taskFamily").asText());
        }
        String generalName = null;
        for (JsonNode scenario : dataset.scenarios()) {
            if ("GENERAL_SERVICE".equals(scenario.path("definitionCode").asText())) {
                generalName = scenario.path("taskName").asText();
            }
        }
        assertEquals("通用任务", generalName);

        String v57 = Files.readString(
                Path.of("src/main/resources/db/migration/V57__rename_general_service_task_family.sql"),
                StandardCharsets.UTF_8);
        assertTrue(v57.contains("task_name = '通用任务'"));
        assertTrue(v57.contains("definition_code = 'GENERAL_SERVICE'"));
    }

    @Test
    void validatesSingleDeviceAndMultiDeviceGeneralServicePlansAndReportsParamDetail() {
        DeviceCapabilityMapper capMapper = mock(DeviceCapabilityMapper.class);
        when(capMapper.existsByCapabilityTypeAndCapabilityStatus(anyString(), eq("ENABLED"))).thenReturn(true);
        PlanValidationService validator = new PlanValidationService(capMapper);

        List<Map<String, Object>> agents = List.of(
                agentWithSchema("MOBILE_ROBOT", "CAP_NOTIFICATION", List.of(
                        Map.of("name", "notificationContent", "type", "String", "required", true))),
                agentWithSchema("SMART_DISPLAY", "CAP_INFO_DISPLAY", List.of(
                        Map.of("name", "contentData", "type", "String", "required", true))),
                agentWithSchema("MOBILE_ROBOT", "CAP_NAVIGATION", List.of(
                        Map.of("name", "targetLocation", "type", "String", "required", true)))
        );

        // 单设备播报（无协同）
        List<Map<String, Object>> singleStep = List.of(
                step(1, "CAP_NOTIFICATION", "播报寻人启事", Map.of("notificationContent", "请张三家属前往问询台"))
        );
        PlanValidationResult singleRes = validator.validate(singleStep, agents, ALL_SEVEN_CAPS, "GENERAL_SERVICE");
        validator.requireCoreScenarioCoverage(singleStep, "GENERAL_SERVICE", singleRes);
        assertTrue(singleRes.isAllPassed(), "单设备通用任务应通过三类校验: " + singleRes.getErrors());

        // 多设备协同（智慧屏展示 + 机器人引导）
        List<Map<String, Object>> multiStep = List.of(
                step(1, "CAP_INFO_DISPLAY", "展示失物招领位置提示", Map.of("contentData", "失物招领处位于服务台")),
                step(2, "CAP_NAVIGATION", "引导旅客前往服务台", Map.of("targetLocation", "SERVICE_DESK"))
        );
        PlanValidationResult multiRes = validator.validate(multiStep, agents, ALL_SEVEN_CAPS, "GENERAL_SERVICE");
        validator.requireCoreScenarioCoverage(multiStep, "GENERAL_SERVICE", multiRes);
        assertTrue(multiRes.isAllPassed(), "多设备通用任务应通过三类校验: " + multiRes.getErrors());

        // 非法多余参数应给出具体原因
        List<Map<String, Object>> badParamStep = List.of(
                step(1, "CAP_NOTIFICATION", "播报通知", Map.of("notificationContent", "测试", "unknownKey", "x"))
        );
        PlanValidationResult badRes = validator.validate(badParamStep, agents, ALL_SEVEN_CAPS, "GENERAL_SERVICE");
        assertFalse(badRes.isAllPassed());
        assertEquals("ERR_CAPABILITY_PARAMETER_INVALID", badRes.getErrors().get(0).getReasonCode());
        assertTrue(badRes.getErrors().get(0).getDescription().contains("未声明的参数"),
                "应保留底层 ParameterValues 失败原因以便纠偏: " + badRes.getErrors().get(0).getDescription());
    }

    @Test
    void orchestratorRetriesOnceForGeneralServiceRetryableDefectAndPassesWhenFixed() {
        TaskMapper taskMapper = mock(TaskMapper.class);
        PlanVersionMapper planVersionMapper = mock(PlanVersionMapper.class);
        ContextSnapshotService snapshotService = mock(ContextSnapshotService.class);
        DeviceCapabilityMapper capMapper = mock(DeviceCapabilityMapper.class);
        when(capMapper.existsByCapabilityTypeAndCapabilityStatus(anyString(), eq("ENABLED"))).thenReturn(true);
        PlanValidationService validationService = new PlanValidationService(capMapper);
        PlanningModelService modelService = mock(PlanningModelService.class);
        RiskAssessmentService riskService = mock(RiskAssessmentService.class);
        BaselineTemplateService baselineService = mock(BaselineTemplateService.class);
        TaskEventService eventService = mock(TaskEventService.class);
        TaskExecutionOrchestrator execOrchestrator = mock(TaskExecutionOrchestrator.class);
        TaskDefinitionService defService = mock(TaskDefinitionService.class);

        Task task = new Task();
        task.setId(901L);
        task.setTaskCode("TASK-20261218-901");
        task.setTaskFamily("GENERAL_SERVICE");
        task.setTaskGoal("在候机楼播报寻人启事");
        task.setStatus(TaskStatus.PLANNING);
        when(taskMapper.findById(901L)).thenReturn(Optional.of(task));
        when(defService.findByCode("GENERAL_SERVICE")).thenReturn(Optional.of(generalDefinition()));
        when(baselineService.matchForDowngrade("GENERAL_SERVICE")).thenReturn(Optional.empty());

        ContextSnapshot snapshot = new ContextSnapshot();
        snapshot.setSnapshotCode("SNAP-901");
        snapshot.setCapabilityCoverage("{\"missing\":[]}");
        snapshot.setAgents("[]");
        snapshot.setGeneratedAt(LocalDateTime.now());
        when(snapshotService.buildSnapshot(eq(901L), anyList())).thenReturn(snapshot);
        when(snapshotService.parseAgents("[]")).thenReturn(List.of(
                agentWithSchema("MOBILE_ROBOT", "CAP_NOTIFICATION", List.of(
                        Map.of("name", "notificationContent", "type", "String", "required", true)))
        ));
        when(snapshotService.capabilityContext(eq(snapshot), anyList())).thenReturn(List.of());
        when(snapshotService.countAvailableCandidates(eq(snapshot), eq("CAP_NOTIFICATION"), eq("GENERAL_SERVICE"))).thenReturn(2);

        PlanningResponse firstInvalid = new PlanningResponse();
        firstInvalid.setResultCode("0");
        firstInvalid.setConfidence(BigDecimal.valueOf(0.85));
        firstInvalid.setCandidateDiverse(false);
        firstInvalid.setPlanSteps(List.of(
                step(1, "CAP_NOTIFICATION", "播报寻人启事", Map.of("notificationContent", "请前往服务台", "extraField", "bad"))
        ));

        PlanningResponse secondValid = new PlanningResponse();
        secondValid.setResultCode("0");
        secondValid.setConfidence(BigDecimal.valueOf(0.9));
        secondValid.setCandidateDiverse(false);
        secondValid.setPlanSteps(List.of(
                step(1, "CAP_NOTIFICATION", "播报寻人启事", Map.of("notificationContent", "请前往服务台"))
        ));
        when(modelService.generatePlan(any())).thenReturn(firstInvalid, secondValid);
        when(riskService.assess(any(), eq("GENERAL_SERVICE"), any(), eq(false), eq(2)))
                .thenReturn(new RiskAssessmentResult("LOW", "LOW_RISK", "校验通过", BigDecimal.valueOf(0.9), "AUTO_EXECUTE", "V1.0"));
        when(planVersionMapper.countByTaskId(901L)).thenReturn(0L);

        TaskPlanningOrchestrator orchestrator = new TaskPlanningOrchestrator(
                taskMapper, planVersionMapper, snapshotService, validationService,
                modelService, riskService, baselineService, eventService, execOrchestrator, defService);
        orchestrator.advance(901L);

        ArgumentCaptor<PlanningRequest> reqCaptor = ArgumentCaptor.forClass(PlanningRequest.class);
        verify(modelService, times(2)).generatePlan(reqCaptor.capture());
        PlanningRequest retryReq = reqCaptor.getAllValues().get(1);
        assertTrue(retryReq.getConstraints().stream().anyMatch(c -> c.contains("纠偏重试") && c.contains("ERR_CAPABILITY_PARAMETER_INVALID")),
                "第二次调用应携带具体的纠偏反馈: " + retryReq.getConstraints());
        verify(execOrchestrator).startExecution(eq(901L), any());
        assertEquals(TaskStatus.PENDING_ASSIGNMENT, task.getStatus());
    }

    @Test
    void orchestratorFallsToPendingManualWhenGeneralServiceRetryStillFailsOrExceedsStepLimit() {
        TaskMapper taskMapper = mock(TaskMapper.class);
        PlanVersionMapper planVersionMapper = mock(PlanVersionMapper.class);
        ContextSnapshotService snapshotService = mock(ContextSnapshotService.class);
        DeviceCapabilityMapper capMapper = mock(DeviceCapabilityMapper.class);
        when(capMapper.existsByCapabilityTypeAndCapabilityStatus(anyString(), eq("ENABLED"))).thenReturn(true);
        PlanValidationService validationService = new PlanValidationService(capMapper);
        PlanningModelService modelService = mock(PlanningModelService.class);
        RiskAssessmentService riskService = mock(RiskAssessmentService.class);
        BaselineTemplateService baselineService = mock(BaselineTemplateService.class);
        TaskEventService eventService = mock(TaskEventService.class);
        TaskExecutionOrchestrator execOrchestrator = mock(TaskExecutionOrchestrator.class);
        TaskDefinitionService defService = mock(TaskDefinitionService.class);

        Task task = new Task();
        task.setId(902L);
        task.setTaskCode("TASK-20261218-902");
        task.setTaskFamily("GENERAL_SERVICE");
        task.setTaskGoal("复杂开放任务");
        task.setStatus(TaskStatus.PLANNING);
        when(taskMapper.findById(902L)).thenReturn(Optional.of(task));
        when(defService.findByCode("GENERAL_SERVICE")).thenReturn(Optional.of(generalDefinition()));
        when(baselineService.matchForDowngrade("GENERAL_SERVICE")).thenReturn(Optional.empty());

        ContextSnapshot snapshot = new ContextSnapshot();
        snapshot.setSnapshotCode("SNAP-902");
        snapshot.setCapabilityCoverage("{\"missing\":[]}");
        snapshot.setAgents("[]");
        when(snapshotService.buildSnapshot(eq(902L), anyList())).thenReturn(snapshot);
        when(snapshotService.parseAgents("[]")).thenReturn(List.of());
        when(snapshotService.capabilityContext(eq(snapshot), anyList())).thenReturn(List.of());

        List<Map<String, Object>> sixSteps = List.of(
                step(1, "CAP_NOTIFICATION", "s1", Map.of()),
                step(2, "CAP_NOTIFICATION", "s2", Map.of()),
                step(3, "CAP_NOTIFICATION", "s3", Map.of()),
                step(4, "CAP_NOTIFICATION", "s4", Map.of()),
                step(5, "CAP_NOTIFICATION", "s5", Map.of()),
                step(6, "CAP_NOTIFICATION", "s6", Map.of())
        );
        PlanningResponse tooMany = new PlanningResponse();
        tooMany.setResultCode("0");
        tooMany.setPlanSteps(sixSteps);
        when(modelService.generatePlan(any())).thenReturn(tooMany);

        TaskPlanningOrchestrator orchestrator = new TaskPlanningOrchestrator(
                taskMapper, planVersionMapper, snapshotService, validationService,
                modelService, riskService, baselineService, eventService, execOrchestrator, defService);
        orchestrator.advance(902L);

        verify(modelService, times(2)).generatePlan(any());
        verify(execOrchestrator, never()).startExecution(anyLong(), any());
        assertEquals(TaskStatus.PENDING_MANUAL, task.getStatus());
        assertTrue(task.getFailureReason().contains("无匹配的已启用基线模板"));
    }

    @Test
    void orchestratorDoesNotRetryGeneralServiceWhenNoOnlineCandidate() {
        TaskMapper taskMapper = mock(TaskMapper.class);
        PlanVersionMapper planVersionMapper = mock(PlanVersionMapper.class);
        ContextSnapshotService snapshotService = mock(ContextSnapshotService.class);
        DeviceCapabilityMapper capMapper = mock(DeviceCapabilityMapper.class);
        when(capMapper.existsByCapabilityTypeAndCapabilityStatus(anyString(), eq("ENABLED"))).thenReturn(true);
        PlanValidationService validationService = new PlanValidationService(capMapper);
        PlanningModelService modelService = mock(PlanningModelService.class);
        RiskAssessmentService riskService = mock(RiskAssessmentService.class);
        BaselineTemplateService baselineService = mock(BaselineTemplateService.class);
        TaskEventService eventService = mock(TaskEventService.class);
        TaskExecutionOrchestrator execOrchestrator = mock(TaskExecutionOrchestrator.class);
        TaskDefinitionService defService = mock(TaskDefinitionService.class);

        Task task = new Task();
        task.setId(903L);
        task.setTaskCode("TASK-20261218-903");
        task.setTaskFamily("GENERAL_SERVICE");
        task.setTaskGoal("播报通知");
        task.setStatus(TaskStatus.PLANNING);
        when(taskMapper.findById(903L)).thenReturn(Optional.of(task));
        when(defService.findByCode("GENERAL_SERVICE")).thenReturn(Optional.of(generalDefinition()));
        when(baselineService.matchForDowngrade("GENERAL_SERVICE")).thenReturn(Optional.empty());

        ContextSnapshot snapshot = new ContextSnapshot();
        snapshot.setSnapshotCode("SNAP-903");
        snapshot.setCapabilityCoverage("{\"missing\":[]}");
        snapshot.setAgents("[]");
        when(snapshotService.buildSnapshot(eq(903L), anyList())).thenReturn(snapshot);
        when(snapshotService.parseAgents("[]")).thenReturn(List.of()); // 无在线候选代理
        when(snapshotService.capabilityContext(eq(snapshot), anyList())).thenReturn(List.of());
        when(planVersionMapper.countByTaskId(903L)).thenReturn(0L);

        PlanningResponse resp = new PlanningResponse();
        resp.setResultCode("0");
        resp.setConfidence(BigDecimal.valueOf(0.8));
        resp.setPlanSteps(List.of(step(1, "CAP_NOTIFICATION", "播报通知", Map.of())));
        when(modelService.generatePlan(any())).thenReturn(resp);

        TaskPlanningOrchestrator orchestrator = new TaskPlanningOrchestrator(
                taskMapper, planVersionMapper, snapshotService, validationService,
                modelService, riskService, baselineService, eventService, execOrchestrator, defService);
        orchestrator.advance(903L);

        verify(modelService, times(1)).generatePlan(any());
        verify(execOrchestrator, never()).startExecution(anyLong(), any());
        assertEquals(TaskStatus.PENDING_MANUAL, task.getStatus());
    }
}
