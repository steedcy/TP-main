package com.airport.ai.auth;

import com.airport.ai.common.CredentialMasker;
import com.airport.ai.common.PageResult;
import com.airport.ai.event.OperationLog;
import com.airport.ai.event.OperationLogMapper;
import com.airport.ai.testsupport.TestSecurityFixtures;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationLogServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @AfterEach void clear() { RequestContextHolder.resetRequestAttributes(); }

    @Test void loginAndUnlockRecordActorRoleAndRequestIp() {
        OperationLogMapper mapper = mock(OperationLogMapper.class);
        OperationLogService service = new OperationLogService(mapper);
        String clientIp = TestSecurityFixtures.testIp(192, 0, 2, 15);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(clientIp);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        User admin = new User();
        admin.setId(3L);
        admin.setUsername("system-admin");
        admin.setRole("SYSTEM_ADMIN");

        service.recordLogin(3L, "system-admin", "SYSTEM_ADMIN", "SUCCESS", request.getRemoteAddr());
        service.recordUnlock("locked-user", admin);

        ArgumentCaptor<OperationLog> captured = ArgumentCaptor.forClass(OperationLog.class);
        verify(mapper, times(2)).insert(captured.capture());
        for (OperationLog log : captured.getAllValues()) {
            assertEquals(3L, log.getUserId());
            assertEquals("system-admin", log.getUsername());
            assertEquals("SYSTEM_ADMIN", log.getRole());
            assertEquals(clientIp, log.getSourceIp());
        }
        assertEquals("locked-user", captured.getAllValues().get(1).getOperationTarget());
    }

    @Test void recordsAndFiltersAllFourOperationResults() {
        List<OperationLog> store = new ArrayList<>();
        OperationLogMapper mapper = mock(OperationLogMapper.class);
        doAnswer(inv -> {
            OperationLog entry = inv.getArgument(0);
            entry.setId((long) (store.size() + 1));
            store.add(entry);
            return 1;
        }).when(mapper).insert(any(OperationLog.class));
        when(mapper.searchPaged(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            String resultFilter = inv.getArgument(2);
            return store.stream()
                    .filter(item -> resultFilter == null || resultFilter.equals(item.getOperationResult()))
                    .toList();
        });

        OperationLogService service = new OperationLogService(mapper);
        String clientIp = TestSecurityFixtures.testIp(198, 51, 100, 8);
        service.record(1L, "admin", "SYSTEM_ADMIN", "DEVICE_UPDATE", "DEV-01", "SUCCESS", clientIp);
        service.record(1L, "admin", "SYSTEM_ADMIN", "ACCESS_DENIED", "/api/v1/users", "FAILED", clientIp);
        service.record(1L, "admin", "SYSTEM_ADMIN", "BASELINE_TEMPLATE_DRY_RUN_RESULT", "TPL-01", "CANCELLED", clientIp);
        service.record(1L, "admin", "SYSTEM_ADMIN", "FORCE_BYPASS_ATTEMPT", "TASK-01 -> FORCE_RELEASE", "INTERCEPTED", clientIp);

        for (String expected : List.of("SUCCESS", "FAILED", "CANCELLED", "INTERCEPTED")) {
            PageResult<OperationLog> page = service.search(null, null, expected, null, null, 1, 20);
            assertEquals(1, page.getContent().size(), "筛选状态 " + expected + " 应精准命中 1 条");
            assertEquals(expected, page.getContent().get(0).getOperationResult());
        }
    }

    @Test void nestedBeforeAndAfterCredentialFieldsAreMaskedBeforePersistence() throws Exception {
        OperationLogMapper mapper = mock(OperationLogMapper.class);
        OperationLogService service = new OperationLogService(mapper);

        String oldCred = TestSecurityFixtures.randomToken("cred-old");
        String newCred = TestSecurityFixtures.randomToken("cred-new");
        String oldKey = TestSecurityFixtures.randomToken("key-old");
        String newKey = TestSecurityFixtures.randomToken("key-new");

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("deviceName", "旧屏");
        before.put("accessCredentialRef", oldCred);
        before.put("apiKey", oldKey);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("deviceName", "新屏");
        after.put("accessCredentialRef", newCred);
        after.put("apiKey", newKey);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", "UPDATE");
        detail.put("before", before);
        detail.put("after", after);

        service.record(2L, "cfg", "CONFIG_ADMIN", "DEVICE_UPDATE", "DEV-01", "SUCCESS", null, detail);

        ArgumentCaptor<OperationLog> captor = ArgumentCaptor.forClass(OperationLog.class);
        verify(mapper).insert(captor.capture());
        String rawJson = captor.getValue().getDetail();
        assertNotNull(rawJson);
        assertFalse(rawJson.contains(oldCred), "变更前凭据不得明文落库");
        assertFalse(rawJson.contains(newCred), "变更后凭据不得明文落库");
        assertFalse(rawJson.contains(oldKey), "变更前密钥不得明文落库");
        assertFalse(rawJson.contains(newKey), "变更后密钥不得明文落库");

        Map<String, Object> parsed = MAPPER.readValue(rawJson, new TypeReference<>() {});
        @SuppressWarnings("unchecked")
        Map<String, Object> parsedBefore = (Map<String, Object>) parsed.get("before");
        @SuppressWarnings("unchecked")
        Map<String, Object> parsedAfter = (Map<String, Object>) parsed.get("after");
        assertEquals("旧屏", parsedBefore.get("deviceName"));
        assertEquals("新屏", parsedAfter.get("deviceName"));
        assertEquals(CredentialMasker.mask(oldCred), parsedBefore.get("accessCredentialRef"));
        assertEquals(CredentialMasker.mask(newCred), parsedAfter.get("accessCredentialRef"));
        assertEquals(CredentialMasker.mask(oldKey), parsedBefore.get("apiKey"));
        assertEquals(CredentialMasker.mask(newKey), parsedAfter.get("apiKey"));
    }
}
