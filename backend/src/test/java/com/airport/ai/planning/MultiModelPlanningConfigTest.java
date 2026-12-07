package com.airport.ai.planning;

import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.device.SystemSettingMapper;
import com.airport.ai.taskdef.TaskDefinitionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class MultiModelPlanningConfigTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @SuppressWarnings("unchecked")
    private HttpResponse<String> response(int status, String body) {
        HttpResponse<String> resp = mock(HttpResponse.class);
        when(resp.statusCode()).thenReturn(status);
        when(resp.body()).thenReturn(body);
        return resp;
    }

    private String openAiEnvelope(String content) throws Exception {
        return mapper.writeValueAsString(Map.of(
                "choices", List.of(Map.of(
                        "finish_reason", "stop",
                        "message", Map.of("content", content))),
                "usage", Map.of("prompt_tokens", 10, "completion_tokens", 5)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void defaultPriorityOrderHasFourQwenModelsAndGpt61SolFifthWithoutKimiK26() {
        SystemSettingMapper settings = mock(SystemSettingMapper.class);
        OperationLogService audit = mock(OperationLogService.class);
        TaskDefinitionMapper defs = mock(TaskDefinitionMapper.class);

        PlanningModelConfigService svc = new PlanningModelConfigService(
                settings, audit, defs, mapper, null, null, null,
                "unit-test-encryption-secret-32chars",
                "https://maas.qianwenaiapi.com/compatible-mode/v1", "sk-dashscope-test-9999", 4096,
                "https://maas.qianwenaiapi.com/compatible-mode/v1", "sk-dashscope-test-9999", "qwen4-max", 4096,
                true, "https://ai.axuremart.com/v1", "sk-fallback-test-5555", "gpt-6.1-sol", 4096,
                30000, 30000, 60000);

        Map<String, Object> view = svc.currentView();
        assertEquals("AUTO_FAILOVER", view.get("activeMode"));
        List<Map<String, Object>> models = (List<Map<String, Object>>) view.get("models");
        assertEquals(5, models.size());
        assertEquals(List.of("MiniMax/MiniMax-M4", "qwen4-max", "kimi-k3.1-pro", "deepseek-v4.1-flash", "gpt-6.1-sol"),
                models.stream().map(m -> m.get("model")).toList());
        assertEquals("https://maas.qianwenaiapi.com/compatible-mode/v1", models.get(0).get("baseUrl"));
        assertEquals("sk****99", models.get(0).get("apiKeyMasked"));
        assertEquals("https://ai.axuremart.com/v1", models.get(4).get("baseUrl"));
        assertEquals("sk****55", models.get(4).get("apiKeyMasked"));
        assertFalse(models.stream().anyMatch(m -> "kimi-k2.6".equals(m.get("model"))));
        assertTrue(svc.hasLiveModelKey());
    }

    @Test
    @SuppressWarnings("unchecked")
    void multiModelUpdateSupportsIndependentKeysCustomModelsReorderAndPersistence() {
        Map<String, String> store = new HashMap<>();
        SystemSettingMapper settings = mock(SystemSettingMapper.class);
        when(settings.findValue(anyString())).thenAnswer(inv -> store.get(inv.getArgument(0)));
        when(settings.upsert(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            return 1;
        });
        OperationLogService audit = mock(OperationLogService.class);
        TaskDefinitionMapper defs = mock(TaskDefinitionMapper.class);

        PlanningModelConfigService svc = new PlanningModelConfigService(
                settings, audit, defs, mapper, null, null, null,
                "unit-test-encryption-secret-32chars",
                "https://maas.qianwenaiapi.com/compatible-mode/v1", "", 4096,
                "https://maas.qianwenaiapi.com/compatible-mode/v1", "", "qwen4-max", 4096,
                true, "https://ai.axuremart.com/v1", "", "gpt-6.1-sol", 4096,
                30000, 30000, 60000);

        User configAdmin = new User();
        configAdmin.setId(2L);
        configAdmin.setUsername("cfgadmin");
        configAdmin.setRole("CONFIG_ADMIN");

        List<PlanningModelConfigService.ModelItemRequest> customList = List.of(
                new PlanningModelConfigService.ModelItemRequest(
                        "m-glm", "智谱 GLM", "https://maas.qianwenaiapi.com/compatible-mode/v1",
                        "MiniMax/MiniMax-M4", "sk-key-glm-1111", false, true),
                new PlanningModelConfigService.ModelItemRequest(
                        "m-qwen", "千问 Max", "https://maas.qianwenaiapi.com/compatible-mode/v1",
                        "qwen4-max", "sk-key-qwen-2222", false, true),
                new PlanningModelConfigService.ModelItemRequest(
                        "m-custom", "自定义模型", "https://custom.example.com/v1",
                        "custom-model-v1", "sk-key-custom-3333", false, true)
        );

        Map<String, Object> saved = svc.update(new PlanningModelConfigService.UpdateRequest(
                null, null, null, null, true, "AUTO_FAILOVER", null, customList,
                null, null, null, null), configAdmin);

        assertEquals("AUTO_FAILOVER", saved.get("activeMode"));
        List<Map<String, Object>> models = (List<Map<String, Object>>) saved.get("models");
        assertEquals(3, models.size());
        assertEquals("sk****11", models.get(0).get("apiKeyMasked"));
        assertEquals("sk****22", models.get(1).get("apiKeyMasked"));
        assertEquals("sk****33", models.get(2).get("apiKeyMasked"));

        // Verify raw keys are encrypted in persisted JSON
        String rawJson = store.get(PlanningModelConfigService.KEY_MODELS_JSON);
        assertNotNull(rawJson);
        assertTrue(rawJson.contains("ENC:"));
        assertFalse(rawJson.contains("sk-key-glm-1111"));
        assertFalse(rawJson.contains("sk-key-qwen-2222"));
        assertFalse(rawJson.contains("sk-key-custom-3333"));

        // Re-save with blank apiKey preserves existing keys; clearApiKey clears only that slot
        List<PlanningModelConfigService.ModelItemRequest> reordered = List.of(
                new PlanningModelConfigService.ModelItemRequest(
                        "m-qwen", "千问 Max", "https://maas.qianwenaiapi.com/compatible-mode/v1",
                        "qwen4-max", "", false, true),
                new PlanningModelConfigService.ModelItemRequest(
                        "m-glm", "智谱 GLM", "https://maas.qianwenaiapi.com/compatible-mode/v1",
                        "MiniMax/MiniMax-M4", "", true, true)
        );
        Map<String, Object> saved2 = svc.update(new PlanningModelConfigService.UpdateRequest(
                null, null, null, null, true, "AUTO_FAILOVER", null, reordered,
                null, null, null, null), configAdmin);
        List<Map<String, Object>> models2 = (List<Map<String, Object>>) saved2.get("models");
        assertEquals(2, models2.size());
        assertEquals("qwen4-max", models2.get(0).get("model"));
        assertEquals("sk****22", models2.get(0).get("apiKeyMasked"));
        assertEquals(false, models2.get(1).get("apiKeyConfigured"));
    }

    @Test
    void multiModelFailoverAdvancesAcrossThreePrioritiesWithDistinctKeys() throws Exception {
        HttpClient http1 = mock(HttpClient.class);
        HttpClient http2 = mock(HttpClient.class);
        HttpClient http3 = mock(HttpClient.class);
        HttpResponse<String> r1 = response(503, "busy");
        HttpResponse<String> r3 = response(200, openAiEnvelope("{\"resultCode\":\"0\",\"hit\":\"MiniMax/MiniMax-M4\"}"));
        when(http1.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(r1);
        when(http2.send(any(), any(HttpResponse.BodyHandler.class))).thenThrow(new HttpTimeoutException("timeout"));
        when(http3.send(any(), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
            HttpRequest req = inv.getArgument(0);
            assertEquals("https://maas.qianwenaiapi.com/compatible-mode/v1/chat/completions", req.uri().toString());
            assertEquals("Bearer key-slot-3", req.headers().firstValue("Authorization").orElseThrow());
            return r3;
        });

        ClaudeChatClient c1 = new ClaudeChatClient(http1, mapper, "https://maas.qianwenaiapi.com/compatible-mode/v1",
                "key-slot-1", "qwen4-max", 4096, 15000);
        ClaudeChatClient c2 = new ClaudeChatClient(http2, mapper, "https://maas.qianwenaiapi.com/compatible-mode/v1",
                "key-slot-2", "kimi-k3.1-pro", 4096, 15000);
        ClaudeChatClient c3 = new ClaudeChatClient(http3, mapper, "https://maas.qianwenaiapi.com/compatible-mode/v1",
                "key-slot-3", "MiniMax/MiniMax-M4", 4096, 15000);

        FailoverChatClient failover = new FailoverChatClient(c1, c2, 15000, 15000, 60000);
        failover.configureModels(List.of(
                new FailoverChatClient.ManagedSlot("s1", "Qwen4", c1.baseUrl(), c1.model(), true, c1),
                new FailoverChatClient.ManagedSlot("s2", "Kimi3.1", c2.baseUrl(), c2.model(), true, c2),
                new FailoverChatClient.ManagedSlot("s3", "GLM5.4", c3.baseUrl(), c3.model(), true, c3)
        ), FailoverChatClient.MODE_AUTO_FAILOVER, "s1");

        JsonNode out = failover.complete("Return JSON", Map.of(), "req-multi-failover");
        assertEquals("MiniMax/MiniMax-M4", out.path("hit").asText());
        assertEquals("PRIORITY_3", failover.lastUsedSlot());
        assertEquals("MiniMax/MiniMax-M4", failover.lastUsedModel());
        verify(http1, times(1)).send(any(), any(HttpResponse.BodyHandler.class));
        verify(http2, times(1)).send(any(), any(HttpResponse.BodyHandler.class));
        verify(http3, times(1)).send(any(), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void controllerPermissionsRestrictUpdateToConfigAdminOnly() throws Exception {
        Method getMethod = PlanningModelConfigController.class.getMethod("get");
        Method updateMethod = PlanningModelConfigController.class.getMethod("update", PlanningModelConfigService.UpdateRequest.class);
        Method logsMethod = PlanningModelConfigController.class.getMethod(
                "listCallLogs", String.class, String.class, String.class, String.class, String.class,
                java.time.LocalDateTime.class, java.time.LocalDateTime.class, int.class, int.class);

        PreAuthorize getAuth = getMethod.getAnnotation(PreAuthorize.class);
        PreAuthorize updateAuth = updateMethod.getAnnotation(PreAuthorize.class);
        PreAuthorize logsAuth = logsMethod.getAnnotation(PreAuthorize.class);

        assertNotNull(getAuth);
        assertTrue(getAuth.value().contains("CONFIG_ADMIN"));
        assertTrue(getAuth.value().contains("SYSTEM_ADMIN"));
        assertTrue(getAuth.value().contains("OPERATOR"));

        assertNotNull(logsAuth);
        assertTrue(logsAuth.value().contains("CONFIG_ADMIN"));
        assertTrue(logsAuth.value().contains("SYSTEM_ADMIN"));
        assertTrue(logsAuth.value().contains("OPERATOR"));

        assertNotNull(updateAuth);
        assertEquals("hasRole('CONFIG_ADMIN')", updateAuth.value());
    }

    @Test
    void clientUnwrapsSingleElementJsonArrayFromQwenModel() throws Exception {
        HttpClient http = mock(HttpClient.class);
        HttpResponse<String> ok = response(200, openAiEnvelope("[{\"resultCode\":\"0\",\"origin\":\"CHECKIN_WEST\"}]"));
        when(http.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(ok);
        ClaudeChatClient client = new ClaudeChatClient(http, mapper,
                "https://maas.qianwenaiapi.com/compatible-mode/v1", "sk-test", "qwen4-max", 4096, 15000);
        JsonNode out = client.complete("Return JSON", Map.of(), "req-arr");
        assertEquals("0", out.path("resultCode").asText());
        assertEquals("CHECKIN_WEST", out.path("origin").asText());
    }
}
