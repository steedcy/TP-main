package com.airport.ai.device;

import com.airport.ai.auth.CurrentUser;
import com.airport.ai.auth.User;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.device.dto.UpdateDeviceRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeviceControllerTest {

    private final DeviceService deviceService = mock(DeviceService.class);
    private final CurrentUser currentUser = mock(CurrentUser.class);
    private final DeviceRegistrationService registrationService = mock(DeviceRegistrationService.class);
    private final ManagedSimulatorService simulators = mock(ManagedSimulatorService.class);
    private final DeviceController controller = new DeviceController(
            deviceService, currentUser, registrationService, simulators);

    private User operator;

    @BeforeEach
    void setUp() {
        operator = new User();
        operator.setId(1L);
        operator.setUsername("cfg_admin");
        operator.setRole("CONFIG_ADMIN");
        when(currentUser.get()).thenReturn(operator);
    }

    @Test
    void disableEditAndReEnableManagedSimulatorLifecycle() {
        String code = "buddy_test_scanner_04";

        // 1. Disable stops managed simulator after updating status
        controller.updateStatus(code, Map.of("status", "INACTIVE"));
        InOrder disableOrder = inOrder(registrationService, simulators);
        disableOrder.verify(registrationService).updateStatus(code, "INACTIVE", operator);
        disableOrder.verify(simulators).stop(code);

        // 2. Edit while INACTIVE delegates cleanly to DeviceService
        UpdateDeviceRequest editReq = new UpdateDeviceRequest();
        editReq.setDeviceName("buddy_test_scanner_04_v2");
        editReq.setAreaCode("隔离区外");
        editReq.setPositionX(new BigDecimal("100"));
        editReq.setPositionY(new BigDecimal("400"));
        editReq.setAccessEndpoint("http://127.0.0.1:18104");
        editReq.setStatusReportInterval(15);

        Device edited = new Device();
        edited.setId(10L);
        edited.setDeviceCode(code);
        edited.setDeviceName("buddy_test_scanner_04_v2");
        edited.setDeviceStatus("INACTIVE");
        when(deviceService.updateByCode(code, editReq, operator)).thenReturn(edited);

        var editResp = controller.update(code, editReq);
        assertEquals("buddy_test_scanner_04_v2", editResp.getData().getDeviceName());

        // 3. Re-enable delegates to registrationService without stopping simulator
        clearInvocations(registrationService, simulators);
        controller.updateStatus(code, Map.of("status", "ACTIVE"));
        verify(registrationService).updateStatus(code, "ACTIVE", operator);
        verify(simulators, never()).stop(any());
    }

    @Test
    void invalidStatusRejectedBeforeTouchingServices() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> controller.updateStatus("SIM_1", Map.of("status", "DELETED")));
        assertEquals(ErrorCode.PARAM_FORMAT_ERROR, ex.getErrorCode());
        verifyNoInteractions(registrationService, simulators);
    }
}
