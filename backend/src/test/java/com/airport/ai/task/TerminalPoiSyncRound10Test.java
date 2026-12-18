package com.airport.ai.task;

import com.airport.ai.auth.CurrentUser;
import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.ApiResponse;
import com.airport.ai.device.Device;
import com.airport.ai.device.DeviceAdapterClient;
import com.airport.ai.device.DeviceAgentMapper;
import com.airport.ai.device.DeviceCapabilityMapper;
import com.airport.ai.device.DeviceCommandMapper;
import com.airport.ai.device.DeviceEventService;
import com.airport.ai.device.DeviceMapper;
import com.airport.ai.device.DeviceService;
import com.airport.ai.device.dto.UpdateDeviceRequest;
import com.airport.ai.devicetype.CapabilityTemplateMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Round 10 (JSAICCSKCX-161): 设备删除/更名与 terminal_pois 联动、
 * 同步忽略 DELETED 设备并清理孤儿 POI、POI 删除容错验证。
 */
class TerminalPoiSyncRound10Test {

    private static final String TEST_ENDPOINT = "http://scanner.example.test:18080";

    private final DeviceMapper deviceMapper = mock(DeviceMapper.class);
    private final DeviceAgentMapper agentMapper = mock(DeviceAgentMapper.class);
    private final TerminalMapMapper terminalMapMapper = mock(TerminalMapMapper.class);

    private DeviceService newDeviceService(TerminalMapMapper mapMapper) {
        return new DeviceService(
                deviceMapper,
                agentMapper,
                mock(OperationLogService.class),
                mock(DeviceEventService.class),
                mock(DeviceAdapterClient.class),
                mock(ApplicationEventPublisher.class),
                30,
                mock(DeviceCapabilityMapper.class),
                mock(TaskExceptionService.class),
                "F2_TEST",
                mock(CapabilityTemplateMapper.class),
                mapMapper
        );
    }

    private User operator() {
        User u = new User();
        u.setId(10L);
        u.setUsername("op_round10");
        u.setRole("OPERATOR");
        return u;
    }

    private Device buildDevice(Long id, String code, String name, String typeCode, boolean sim, String simType) {
        Device d = new Device();
        d.setId(id);
        d.setDeviceCode(code);
        d.setDeviceName(name);
        d.setDeviceTypeCode(typeCode);
        d.setIsSimulator(sim);
        d.setSimulatedDeviceType(simType);
        d.setDeviceStatus("INACTIVE");
        d.setConnectionTestStatus("PASSED");
        d.setAreaCode("F2_TEST");
        d.setPositionX(new BigDecimal("500"));
        d.setPositionY(new BigDecimal("420"));
        d.setAccessEndpoint(TEST_ENDPOINT);
        d.setAccessCredentialRef("cred-ref-r10");
        d.setStatusReportInterval(15);
        when(deviceMapper.findById(id)).thenReturn(Optional.of(d));
        return d;
    }

    private UpdateDeviceRequest updateReq(String newName) {
        UpdateDeviceRequest req = new UpdateDeviceRequest();
        req.setDeviceName(newName);
        req.setAreaCode("F2_TEST");
        req.setPositionX(new BigDecimal("500"));
        req.setPositionY(new BigDecimal("420"));
        req.setAccessEndpoint(TEST_ENDPOINT);
        req.setAccessCredentialRef("cred-ref-r10");
        req.setStatusReportInterval(15);
        return req;
    }

    @Test
    void terminalMapMapperSqlFiltersDeletedAndCleansOrphans() throws Exception {
        Method findScanners = TerminalMapMapper.class.getMethod("findBaggageScanners");
        String findSql = String.join(" ", findScanners.getAnnotation(Select.class).value());
        assertTrue(findSql.contains("device_status <> 'DELETED'"), "findBaggageScanners 必须过滤 DELETED 设备");

        Method syncPoi = TerminalMapMapper.class.getMethod(
                "syncPoiByDeviceCode", String.class, String.class, BigDecimal.class, BigDecimal.class);
        String syncSql = String.join(" ", syncPoi.getAnnotation(Update.class).value());
        assertTrue(syncSql.contains("poi_name = #{poiName}"), "syncPoiByDeviceCode 必须同步更新 poi_name");

        Method deleteOrphans = TerminalMapMapper.class.getMethod("deleteOrphanDevicePois");
        String orphanSql = String.join(" ", deleteOrphans.getAnnotation(Delete.class).value());
        assertTrue(orphanSql.contains("linked_device_code IS NOT NULL"));
        assertTrue(orphanSql.contains("TRIM(linked_device_code) <> ''"));
        assertTrue(orphanSql.contains("NOT EXISTS"));
        assertTrue(orphanSql.contains("device_status <> 'DELETED'"));
    }

    @Test
    void syncScannersDeletesOrphansUpdatesExistingNameAndInsertsMissing() {
        CurrentUser currentUser = mock(CurrentUser.class);
        when(currentUser.get()).thenReturn(operator());
        TaskBoardController controller = new TaskBoardController(
                mock(TaskService.class),
                mock(DeviceCommandMapper.class),
                terminalMapMapper,
                currentUser
        );

        Map<String, Object> existing = new LinkedHashMap<>();
        existing.put("deviceCode", "SIM_SCAN_01");
        existing.put("deviceName", "西侧新测量仪");
        existing.put("x", new BigDecimal("520"));
        existing.put("y", new BigDecimal("425"));
        existing.put("zone", "值机区-西");

        Map<String, Object> created = new LinkedHashMap<>();
        created.put("deviceCode", "SIM_SCAN_02");
        created.put("deviceName", "东侧测量仪");
        created.put("x", new BigDecimal("1420"));
        created.put("y", new BigDecimal("425"));
        created.put("zone", "值机区-东");

        Map<String, Object> blankName = new LinkedHashMap<>();
        blankName.put("deviceCode", "SIM_SCAN_03");
        blankName.put("deviceName", "   ");
        blankName.put("x", new BigDecimal("900"));
        blankName.put("y", new BigDecimal("425"));
        blankName.put("zone", null);

        when(terminalMapMapper.findBaggageScanners()).thenReturn(List.of(existing, created, blankName));
        when(terminalMapMapper.syncPoiByDeviceCode(eq("SIM_SCAN_01"), eq("西侧新测量仪测量点"), any(), any())).thenReturn(1);
        when(terminalMapMapper.syncPoiByDeviceCode(eq("SIM_SCAN_02"), eq("东侧测量仪测量点"), any(), any())).thenReturn(0);
        when(terminalMapMapper.syncPoiByDeviceCode(eq("SIM_SCAN_03"), eq("SIM_SCAN_03测量点"), any(), any())).thenReturn(1);
        when(terminalMapMapper.findAllPois()).thenReturn(List.of(Map.of("poiCode", "MEASURE_WEST")));

        ApiResponse<List<Map<String, Object>>> resp = controller.syncScanners();

        assertEquals(200, resp.getCode());
        assertEquals(1, resp.getData().size());

        InOrder order = inOrder(terminalMapMapper);
        order.verify(terminalMapMapper).deleteOrphanDevicePois();
        order.verify(terminalMapMapper).findBaggageScanners();
        order.verify(terminalMapMapper).syncPoiByDeviceCode("SIM_SCAN_01", "西侧新测量仪测量点",
                new BigDecimal("520"), new BigDecimal("425"));
        order.verify(terminalMapMapper).syncPoiByDeviceCode("SIM_SCAN_02", "东侧测量仪测量点",
                new BigDecimal("1420"), new BigDecimal("425"));
        order.verify(terminalMapMapper).insertPoi("测量点_SIM_SCAN_02", "东侧测量仪测量点", "MEASURE",
                new BigDecimal("1420"), new BigDecimal("425"), "值机区-东", "SIM_SCAN_02", "op_round10");
        order.verify(terminalMapMapper).syncPoiByDeviceCode("SIM_SCAN_03", "SIM_SCAN_03测量点",
                new BigDecimal("900"), new BigDecimal("425"));
        order.verify(terminalMapMapper).findAllPois();
    }

    @Test
    void deletePoiHandlesExistingAndMissingIdIdempotently() {
        TaskBoardController controller = new TaskBoardController(
                mock(TaskService.class),
                mock(DeviceCommandMapper.class),
                terminalMapMapper,
                mock(CurrentUser.class)
        );
        when(terminalMapMapper.findAllPois()).thenReturn(List.of());

        when(terminalMapMapper.deletePoi(101L)).thenReturn(1);
        ApiResponse<List<Map<String, Object>>> okResp = controller.deletePoi(101L);
        assertEquals(200, okResp.getCode());
        assertEquals("success", okResp.getMessage());

        when(terminalMapMapper.deletePoi(999L)).thenReturn(0);
        ApiResponse<List<Map<String, Object>>> missingResp = controller.deletePoi(999L);
        assertEquals(200, missingResp.getCode());
        assertEquals("该 POI 不存在或已被删除", missingResp.getMessage());
        assertNotNull(missingResp.getData());
    }

    @Test
    void deleteDeviceRemovesLinkedPoiOnlyForBaggageScannerOrSimulator() {
        DeviceService service = newDeviceService(terminalMapMapper);
        when(agentMapper.findByDeviceId(any())).thenReturn(Optional.empty());

        buildDevice(1L, "SIM_BUDDY", "Buddy测量仪", "SIMULATOR", true, "BAGGAGE_SCANNER");
        service.delete(1L, operator());
        verify(terminalMapMapper).deletePoiByLinkedDeviceCode("SIM_BUDDY");

        buildDevice(2L, "REAL_SCAN", "实体测量仪", "BAGGAGE_SCANNER", false, null);
        service.delete(2L, operator());
        verify(terminalMapMapper).deletePoiByLinkedDeviceCode("REAL_SCAN");

        buildDevice(3L, "SIM_ROBOT", "引导机器人", "SIMULATOR", true, "MOBILE_ROBOT");
        service.delete(3L, operator());
        verify(terminalMapMapper, never()).deletePoiByLinkedDeviceCode("SIM_ROBOT");
    }

    @Test
    void renameDeviceUpdatesLinkedPoiNameOnlyForBaggageScannerWhenChanged() {
        DeviceService service = newDeviceService(terminalMapMapper);

        buildDevice(11L, "SIM_BUDDY", "旧测量仪", "SIMULATOR", true, "BAGGAGE_SCANNER");
        service.update(11L, updateReq("Buddy改名后设备"), operator());
        verify(terminalMapMapper).updatePoiNameByLinkedDeviceCode("SIM_BUDDY", "Buddy改名后设备测量点");

        // 名称未变时不重复更新 POI 名称
        service.update(11L, updateReq("Buddy改名后设备"), operator());
        verify(terminalMapMapper, times(1)).updatePoiNameByLinkedDeviceCode(eq("SIM_BUDDY"), any());

        // 非行李测量设备改名不联动 POI
        buildDevice(12L, "SIM_DISP", "旧航显", "SIMULATOR", true, "SMART_DISPLAY");
        service.update(12L, updateReq("新航显"), operator());
        verify(terminalMapMapper, never()).updatePoiNameByLinkedDeviceCode(eq("SIM_DISP"), any());
    }

    @Test
    void legacyElevenArgConstructorWorksWithoutTerminalMapMapper() {
        DeviceService legacyService = new DeviceService(
                deviceMapper,
                agentMapper,
                mock(OperationLogService.class),
                mock(DeviceEventService.class),
                mock(DeviceAdapterClient.class),
                mock(ApplicationEventPublisher.class),
                30,
                mock(DeviceCapabilityMapper.class),
                mock(TaskExceptionService.class),
                "F2_TEST",
                mock(CapabilityTemplateMapper.class)
        );
        when(agentMapper.findByDeviceId(21L)).thenReturn(Optional.empty());
        buildDevice(21L, "SIM_LEGACY", "旧构造测试仪", "SIMULATOR", true, "BAGGAGE_SCANNER");
        assertDoesNotThrow(() -> legacyService.update(21L, updateReq("新名称"), operator()));
        assertDoesNotThrow(() -> legacyService.delete(21L, operator()));
    }
}
