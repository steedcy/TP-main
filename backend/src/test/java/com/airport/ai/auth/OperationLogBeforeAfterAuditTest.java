package com.airport.ai.auth;

import com.airport.ai.baseline.BaselineTemplate;
import com.airport.ai.baseline.BaselineTemplateMapper;
import com.airport.ai.baseline.BaselineTemplateService;
import com.airport.ai.baseline.dto.ParamMapping;
import com.airport.ai.baseline.dto.TemplateStep;
import com.airport.ai.baseline.dto.UpdateBaselineTemplateRequest;
import com.airport.ai.common.CredentialMasker;
import com.airport.ai.device.*;
import com.airport.ai.device.dto.UpdateDeviceCapabilityRequest;
import com.airport.ai.device.dto.UpdateDeviceRequest;
import com.airport.ai.devicetype.CapabilityTemplateMapper;
import com.airport.ai.devicetype.DeviceTypeCapabilityService;
import com.airport.ai.devicetype.dto.ParamDefinition;
import com.airport.ai.event.OperationLog;
import com.airport.ai.event.OperationLogMapper;
import com.airport.ai.task.TaskExceptionService;
import com.airport.ai.taskdef.TaskDefinition;
import com.airport.ai.taskdef.TaskDefinitionMapper;
import com.airport.ai.taskdef.TaskDefinitionService;
import com.airport.ai.taskdef.dto.UpdateTaskDefinitionRequest;
import com.airport.ai.testsupport.TestSecurityFixtures;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 验证 Round 4 (JSAICCSKCX-124)：各业务变更/启停/删除操作统一写入 before/after 关键字段摘要，
 * 且凭据字段严格经 CredentialMasker 掩码后落库。
 */
class OperationLogBeforeAfterAuditTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final List<OperationLog> persisted = new ArrayList<>();
    private OperationLogService operationLogService;
    private User cfgAdmin;

    @BeforeEach
    void setUp() {
        persisted.clear();
        OperationLogMapper logMapper = mock(OperationLogMapper.class);
        doAnswer(inv -> {
            persisted.add(inv.getArgument(0));
            return 1;
        }).when(logMapper).insert(any(OperationLog.class));
        operationLogService = new OperationLogService(logMapper);

        cfgAdmin = new User();
        cfgAdmin.setId(2L);
        cfgAdmin.setUsername("cfg-admin");
        cfgAdmin.setRole("CONFIG_ADMIN");
    }

    @Test
    @SuppressWarnings("unchecked")
    void deviceUpdateStatusAndDeletePersistBeforeAfterWithMaskedCredentials() throws Exception {
        DeviceMapper deviceMapper = mock(DeviceMapper.class);
        DeviceAgentMapper agentMapper = mock(DeviceAgentMapper.class);
        DeviceService deviceService = new DeviceService(
                deviceMapper, agentMapper, operationLogService,
                mock(DeviceEventService.class), mock(DeviceAdapterClient.class),
                mock(ApplicationEventPublisher.class), 100,
                mock(DeviceCapabilityMapper.class), mock(TaskExceptionService.class),
                "隔离区内,隔离区外", mock(CapabilityTemplateMapper.class));

        String oldCred = TestSecurityFixtures.randomToken("dev-cred-old");
        String newCred = TestSecurityFixtures.randomToken("dev-cred-new");

        Device existing = new Device();
        existing.setId(10L);
        existing.setDeviceCode("DEV-AUDIT-01");
        existing.setDeviceName("旧登机口屏");
        existing.setDeviceTypeCode("SMART_DISPLAY");
        existing.setDeviceStatus("ACTIVE");
        existing.setAreaCode("隔离区内");
        existing.setPositionX(new BigDecimal("100.00"));
        existing.setPositionY(new BigDecimal("120.00"));
        existing.setAccessEndpoint("http://display-old.example.test:8091");
        existing.setAccessCredentialRef(oldCred);
        existing.setStatusReportInterval(30);
        existing.setConnectionTestStatus("PASSED");
        existing.setIsSimulator(false);

        when(deviceMapper.findById(10L)).thenReturn(Optional.of(existing));
        when(agentMapper.findByDeviceId(10L)).thenReturn(Optional.empty());

        UpdateDeviceRequest req = new UpdateDeviceRequest();
        req.setDeviceName("新登机口屏");
        req.setAreaCode("隔离区内");
        req.setPositionX(new BigDecimal("150.00"));
        req.setPositionY(new BigDecimal("130.00"));
        req.setAccessEndpoint("http://display-new.example.test:8091");
        req.setAccessCredentialRef(newCred);
        req.setStatusReportInterval(15);

        deviceService.update(10L, req, cfgAdmin);
        deviceService.updateStatus(10L, "INACTIVE", cfgAdmin);
        deviceService.delete(10L, cfgAdmin);

        assertEquals(3, persisted.size());

        // 1. DEVICE_UPDATE
        OperationLog updateLog = persisted.get(0);
        assertEquals("DEVICE_UPDATE", updateLog.getOperationType());
        assertFalse(updateLog.getDetail().contains(oldCred));
        assertFalse(updateLog.getDetail().contains(newCred));
        Map<String, Object> updateJson = parseDetail(updateLog);
        Map<String, Object> updateBefore = (Map<String, Object>) updateJson.get("before");
        Map<String, Object> updateAfter = (Map<String, Object>) updateJson.get("after");
        assertEquals("旧登机口屏", updateBefore.get("deviceName"));
        assertEquals("新登机口屏", updateAfter.get("deviceName"));
        assertEquals(CredentialMasker.mask(oldCred), updateBefore.get("accessCredentialRef"));
        assertEquals(CredentialMasker.mask(newCred), updateAfter.get("accessCredentialRef"));

        // 2. DEVICE_STATUS_CHANGE
        OperationLog statusLog = persisted.get(1);
        assertEquals("DEVICE_STATUS_CHANGE", statusLog.getOperationType());
        Map<String, Object> statusJson = parseDetail(statusLog);
        assertEquals("ACTIVE", ((Map<String, Object>) statusJson.get("before")).get("deviceStatus"));
        assertEquals("INACTIVE", ((Map<String, Object>) statusJson.get("after")).get("deviceStatus"));

        // 3. DEVICE_DELETE
        OperationLog deleteLog = persisted.get(2);
        assertEquals("DEVICE_DELETE", deleteLog.getOperationType());
        Map<String, Object> deleteJson = parseDetail(deleteLog);
        assertEquals("DEV-AUDIT-01", ((Map<String, Object>) deleteJson.get("before")).get("deviceCode"));
        assertNull(deleteJson.get("after"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void deviceCapabilityUpdateAndStatusPersistBeforeAfter() throws Exception {
        DeviceCapabilityMapper capMapper = mock(DeviceCapabilityMapper.class);
        DeviceMapper deviceMapper = mock(DeviceMapper.class);
        DeviceCapabilityService service = new DeviceCapabilityService(
                capMapper, deviceMapper, mock(CapabilityTemplateMapper.class),
                mock(DeviceTypeCapabilityService.class), operationLogService,
                mock(DeviceAgentMapper.class), mock(DeviceAgentMessagingService.class));

        Device device = new Device();
        device.setId(20L);
        device.setDeviceCode("DEV-CAP-01");
        when(deviceMapper.findById(20L)).thenReturn(Optional.of(device));

        DeviceCapability cap = new DeviceCapability();
        cap.setDeviceId(20L);
        cap.setCapabilityCode("CAP_SHOW");
        cap.setCapabilityName("旧屏幕展示");
        cap.setCapabilityType("CAP_INFO_DISPLAY");
        cap.setCapabilityStatus("ENABLED");
        cap.setTestPassed(true);
        cap.setInputParams("[]");
        cap.setOutputParams("[]");
        when(capMapper.findByDeviceIdAndCapabilityCode(20L, "CAP_SHOW")).thenReturn(Optional.of(cap));

        UpdateDeviceCapabilityRequest req = new UpdateDeviceCapabilityRequest();
        req.setCapabilityName("新屏幕展示");
        req.setInputParams(List.of());
        req.setOutputParams(List.of());
        req.setApplicableCondition("候机区");
        req.setCapabilityDescription("更新说明");

        service.update(20L, "CAP_SHOW", req, cfgAdmin);
        cap.setTestPassed(true);
        service.updateStatus(20L, "CAP_SHOW", "ENABLED", cfgAdmin);

        assertEquals(2, persisted.size());
        Map<String, Object> updJson = parseDetail(persisted.get(0));
        assertEquals("旧屏幕展示", ((Map<String, Object>) updJson.get("before")).get("capabilityName"));
        assertEquals("新屏幕展示", ((Map<String, Object>) updJson.get("after")).get("capabilityName"));

        Map<String, Object> statusJson = parseDetail(persisted.get(1));
        assertEquals("UNTESTED", ((Map<String, Object>) statusJson.get("before")).get("capabilityStatus"));
        assertEquals("ENABLED", ((Map<String, Object>) statusJson.get("after")).get("capabilityStatus"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void baselineTemplateUpdateEnableDisableDeletePersistBeforeAfter() throws Exception {
        BaselineTemplateMapper tplMapper = mock(BaselineTemplateMapper.class);
        DeviceCapabilityMapper capMapper = mock(DeviceCapabilityMapper.class);
        BaselineTemplateService service = new BaselineTemplateService(
                tplMapper, capMapper, operationLogService, mock(TaskDefinitionService.class));

        BaselineTemplate tpl = new BaselineTemplate();
        tpl.setId(30L);
        tpl.setTemplateName("超大行李应急模板");
        tpl.setTaskFamily("OVERSIZE_BAGGAGE_HANDLING");
        tpl.setTemplateVersion("V1.0");
        tpl.setTemplateStatus("DRY_RUN_PASSED");
        tpl.setIsPreset(false);
        tpl.setInputParams("[]");
        tpl.setSteps("[]");
        when(tplMapper.findById(30L)).thenReturn(Optional.of(tpl));
        when(capMapper.existsByCapabilityTypeAndCapabilityStatus("CAP_INFO_DISPLAY", "ENABLED")).thenReturn(true);

        ParamDefinition input = new ParamDefinition();
        input.setName("gate");
        input.setType("String");
        input.setRequired(true);

        ParamMapping mapping = new ParamMapping();
        mapping.setTarget("message");
        mapping.setSource("TEMPLATE_INPUT.gate");

        TemplateStep step = new TemplateStep();
        step.setCapabilityType("CAP_INFO_DISPLAY");
        step.setCompletionCondition("shown");
        step.setParamMapping(List.of(mapping));

        UpdateBaselineTemplateRequest updReq = new UpdateBaselineTemplateRequest();
        updReq.setInputParams(List.of(input));
        updReq.setSteps(List.of(step));

        service.enable(30L, cfgAdmin);
        service.disable(30L, cfgAdmin);
        service.update(30L, updReq, cfgAdmin);
        service.delete(30L, cfgAdmin);

        assertEquals(4, persisted.size());
        Map<String, Object> enableJson = parseDetail(persisted.get(0));
        assertEquals("DRY_RUN_PASSED", ((Map<String, Object>) enableJson.get("before")).get("templateStatus"));
        assertEquals("ENABLED", ((Map<String, Object>) enableJson.get("after")).get("templateStatus"));

        Map<String, Object> disableJson = parseDetail(persisted.get(1));
        assertEquals("ENABLED", ((Map<String, Object>) disableJson.get("before")).get("templateStatus"));
        assertEquals("DISABLED", ((Map<String, Object>) disableJson.get("after")).get("templateStatus"));

        Map<String, Object> updateJson = parseDetail(persisted.get(2));
        assertEquals("V1.0", ((Map<String, Object>) updateJson.get("before")).get("templateVersion"));
        assertEquals("V1.1", ((Map<String, Object>) updateJson.get("after")).get("templateVersion"));

        Map<String, Object> deleteJson = parseDetail(persisted.get(3));
        assertEquals("超大行李应急模板", ((Map<String, Object>) deleteJson.get("before")).get("templateName"));
        assertNull(deleteJson.get("after"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void taskDefinitionAndHeartbeatUpdatePersistBeforeAfter() throws Exception {
        TaskDefinitionMapper defMapper = mock(TaskDefinitionMapper.class);
        DeviceCapabilityMapper capMapper = mock(DeviceCapabilityMapper.class);
        TaskDefinitionService defService = new TaskDefinitionService(defMapper, capMapper, operationLogService);

        TaskDefinition def = new TaskDefinition();
        def.setId(40L);
        def.setDefinitionCode("EXT_TEST0001");
        def.setTaskName("自定义协同任务");
        def.setDefinitionStatus("ENABLED");
        def.setGoalTemplate("旧目标模板");
        def.setIsPreset(false);
        when(defMapper.findById(40L)).thenReturn(Optional.of(def));
        when(capMapper.existsByCapabilityTypeAndCapabilityStatus("CAP_INFO_DISPLAY", "ENABLED")).thenReturn(true);

        UpdateTaskDefinitionRequest req = new UpdateTaskDefinitionRequest();
        req.setGoalTemplate("新目标模板");
        req.setSceneParams(List.of());
        req.setAvailableCapabilityTypes(List.of("CAP_INFO_DISPLAY"));
        req.setConstraintDescription("新约束");
        req.setCompletionCondition("新完成条件");

        defService.update(40L, req, cfgAdmin);
        defService.disable(40L, cfgAdmin);
        defService.enable(40L, cfgAdmin);
        defService.delete(40L, cfgAdmin);

        SystemSettingMapper settingMapper = mock(SystemSettingMapper.class);
        when(settingMapper.findValue(HeartbeatSettingService.KEY)).thenReturn("30");
        HeartbeatSettingService hbService = new HeartbeatSettingService(settingMapper, operationLogService, 30);
        hbService.update(45, cfgAdmin);

        assertEquals(5, persisted.size());
        Map<String, Object> defUpd = parseDetail(persisted.get(0));
        assertEquals("旧目标模板", ((Map<String, Object>) defUpd.get("before")).get("goalTemplate"));
        assertEquals("新目标模板", ((Map<String, Object>) defUpd.get("after")).get("goalTemplate"));

        Map<String, Object> defDis = parseDetail(persisted.get(1));
        assertEquals("ENABLED", ((Map<String, Object>) defDis.get("before")).get("definitionStatus"));
        assertEquals("DISABLED", ((Map<String, Object>) defDis.get("after")).get("definitionStatus"));

        Map<String, Object> defEn = parseDetail(persisted.get(2));
        assertEquals("DISABLED", ((Map<String, Object>) defEn.get("before")).get("definitionStatus"));
        assertEquals("ENABLED", ((Map<String, Object>) defEn.get("after")).get("definitionStatus"));

        Map<String, Object> defDel = parseDetail(persisted.get(3));
        assertEquals("自定义协同任务", ((Map<String, Object>) defDel.get("before")).get("taskName"));
        assertNull(defDel.get("after"));

        Map<String, Object> hbUpd = parseDetail(persisted.get(4));
        assertEquals(30, ((Map<String, Object>) hbUpd.get("before")).get("heartbeatTimeoutSeconds"));
        assertEquals(45, ((Map<String, Object>) hbUpd.get("after")).get("heartbeatTimeoutSeconds"));
    }

    private Map<String, Object> parseDetail(OperationLog log) throws Exception {
        assertNotNull(log.getDetail());
        return MAPPER.readValue(log.getDetail(), new TypeReference<>() {});
    }
}
