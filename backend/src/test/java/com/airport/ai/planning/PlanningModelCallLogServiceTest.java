package com.airport.ai.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PlanningModelCallLogServiceTest {

    @Test
    void recordsPlanningCallWithFullInputRawResponseRationaleAndTokens() {
        PlanningModelCallLogMapper mapper = mock(PlanningModelCallLogMapper.class);
        doAnswer(inv -> {
            PlanningModelCallLog log = inv.getArgument(0);
            log.setId(42L);
            return 1;
        }).when(mapper).insert(any(PlanningModelCallLog.class));

        PlanningModelCallLogService service = new PlanningModelCallLogService(mapper, new ObjectMapper());

        PlanningRequest req = new PlanningRequest();
        req.setRequestId("req-plan-001");
        req.setTaskGoal("引导旅客前往G04登机口");
        req.setTaskFamily("SPECIAL_PASSENGER_SERVICE");

        PlanningResponse resp = new PlanningResponse();
        resp.setResultCode("0");
        resp.setPlanRationale("优先指派空闲移动机器人执行陪同与信息播报");
        resp.setConfidence(new BigDecimal("0.92"));
        resp.setPlanSteps(List.of(Map.of("stepSeq", 1, "capabilityType", "CAP_ESCORT")));

        Long logId;
        try (PlanningModelCallContext.Scope scope = PlanningModelCallContext.open()) {
            PlanningModelCallContext.recordRequest("SECONDARY", "gpt-6.1-sol", "SYSTEM_PROMPT_TEXT", "{\"request\":{\"taskGoal\":\"引导旅客前往G04登机口\"}}");
            PlanningModelCallContext.recordResponse("{\"resultCode\":\"0\",\"planRationale\":\"优先指派空闲移动机器人执行陪同与信息播报\"}", 845L, 1200, 350);
            logId = service.recordPlanning(101L, "TASK-20261203-0001",
                    PlanningModelCallLog.CALL_TYPE_PLAN_GENERATION, req, resp, null, scope.draft(), 900L);
        }

        assertEquals(42L, logId);
        ArgumentCaptor<PlanningModelCallLog> captor = ArgumentCaptor.forClass(PlanningModelCallLog.class);
        verify(mapper).insert(captor.capture());
        PlanningModelCallLog saved = captor.getValue();
        assertEquals("req-plan-001", saved.getRequestId());
        assertEquals(101L, saved.getTaskId());
        assertEquals("TASK-20261203-0001", saved.getTaskCode());
        assertEquals("PLAN_GENERATION", saved.getCallType());
        assertEquals("SECONDARY", saved.getProvider());
        assertEquals("gpt-6.1-sol", saved.getModelName());
        assertEquals("SYSTEM_PROMPT_TEXT", saved.getSystemPrompt());
        assertTrue(saved.getRequestPayload().contains("引导旅客前往G04登机口"));
        assertTrue(saved.getRawResponse().contains("planRationale"));
        assertEquals("优先指派空闲移动机器人执行陪同与信息播报", saved.getPlanRationale());
        assertEquals("SUCCESS", saved.getStatus());
        assertEquals("0", saved.getResultCode());
        assertEquals(845L, saved.getElapsedMs());
        assertEquals(1200, saved.getInputTokens());
        assertEquals(350, saved.getOutputTokens());
        assertEquals(1550, saved.getTotalTokens());

        service.bindTaskEvent(42L, 999L);
        verify(mapper).updateTaskEventId(42L, 999L);
    }

    @Test
    void recordsFailedGoalUnderstandingCallWhenResponseIsNull() {
        PlanningModelCallLogMapper mapper = mock(PlanningModelCallLogMapper.class);
        PlanningModelCallLogService service = new PlanningModelCallLogService(mapper, new ObjectMapper());

        GoalUnderstandingRequest req = new GoalUnderstandingRequest();
        req.setRequestId("req-goal-fail");
        req.setTaskGoal("处理超规行李");

        try (PlanningModelCallContext.Scope scope = PlanningModelCallContext.open()) {
            PlanningModelCallContext.recordRequest("PRIMARY", "kimi-k2.6", "GOAL_PROMPT", "{\"request\":{\"taskGoal\":\"处理超规行李\"}}");
            PlanningModelCallContext.recordFailure("{\"error\":\"timeout\"}", 30001L, "1003", "Kimi 调用超时");
            service.recordGoalUnderstanding(102L, "TASK-20261203-0002", req, null,
                    new RuntimeException("Kimi 调用超时"), scope.draft(), 30005L);
        }

        ArgumentCaptor<PlanningModelCallLog> captor = ArgumentCaptor.forClass(PlanningModelCallLog.class);
        verify(mapper).insert(captor.capture());
        PlanningModelCallLog saved = captor.getValue();
        assertEquals("GOAL_UNDERSTANDING", saved.getCallType());
        assertEquals("FAILED", saved.getStatus());
        assertEquals("1003", saved.getResultCode());
        assertEquals("Kimi 调用超时", saved.getErrorMessage());
        assertEquals("{\"error\":\"timeout\"}", saved.getRawResponse());
        assertEquals(30001L, saved.getElapsedMs());
    }
}
