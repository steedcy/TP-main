package com.airport.ai.device;

import com.airport.ai.auth.CurrentUser;
import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.PageResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringJUnitConfig(SimulatorManagementAuthorizationTest.Config.class)
class SimulatorManagementAuthorizationTest {
    @Autowired SimulatorManagementController controller;
    @Autowired DeviceService deviceService;
    @Autowired DeviceAgentMapper agentMapper;
    @Autowired DeviceEventService eventService;
    @Autowired DeviceCommandMapper commandMapper;
    @Autowired DeviceAdapterClient adapterClient;
    @Autowired CurrentUser currentUser;
    @Autowired OperationLogService operationLogService;

    private Device device;
    private DeviceAgent agent;

    @BeforeEach
    void setUp() {
        device = new Device();
        device.setId(4L);
        device.setDeviceCode("SIM_AUTH");
        device.setDeviceName("鉴权测试仿真器");
        device.setDeviceTypeCode("SIMULATOR");
        device.setIsSimulator(true);
        device.setSimulatedDeviceType("BAGGAGE_SCANNER");

        agent = new DeviceAgent();
        agent.setId(8L);
        agent.setAgentCode("AGENT_AUTH");
        agent.setDeviceId(4L);

        when(deviceService.list("SIMULATOR", null, null, 1, 100))
                .thenReturn(new PageResult<>(List.of(device), 1, 1, 100));
        when(deviceService.getByCode("SIM_AUTH")).thenReturn(device);
        when(agentMapper.findByDeviceId(4L)).thenReturn(Optional.of(agent));
        when(eventService.listByAgent(8L)).thenReturn(List.of());
        when(commandMapper.findRecentByAgentCode("AGENT_AUTH", 100)).thenReturn(List.of());

        User user = new User();
        user.setId(1L);
        user.setUsername("cfg-user");
        user.setRole("CONFIG_ADMIN");
        when(currentUser.get()).thenReturn(user);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        reset(deviceService, agentMapper, eventService, commandMapper, adapterClient, currentUser, operationLogService);
    }

    @Test
    void configAdminCanControlOnlineAndScenario() {
        authenticate("CONFIG_ADMIN");
        var onlineResp = controller.online("SIM_AUTH", Map.of("onlineStatus", "OFFLINE"));
        var scenarioResp = controller.scenario("SIM_AUTH", Map.of("scenarioResult", "TIMEOUT"));

        assertEquals("OFFLINE", onlineResp.getData().get("onlineStatus"));
        assertEquals("TIMEOUT", scenarioResp.getData().get("scenarioResult"));
        verify(adapterClient).setSimulatorOnline(device, false);
        verify(adapterClient).setSimulatorScenario(device, "TIMEOUT");
    }

    @Test
    void systemAdminCannotControlOnlineOrScenario() {
        authenticate("SYSTEM_ADMIN");
        assertThrows(AccessDeniedException.class,
                () -> controller.online("SIM_AUTH", Map.of("onlineStatus", "ONLINE")));
        assertThrows(AccessDeniedException.class,
                () -> controller.scenario("SIM_AUTH", Map.of("scenarioResult", "FAILED")));
        verifyNoInteractions(adapterClient, operationLogService);
    }

    @Test
    void operatorCannotControlOnlineOrScenario() {
        authenticate("OPERATOR");
        assertThrows(AccessDeniedException.class,
                () -> controller.online("SIM_AUTH", Map.of("onlineStatus", "OFFLINE")));
        assertThrows(AccessDeniedException.class,
                () -> controller.scenario("SIM_AUTH", Map.of("scenarioResult", "SUCCESS")));
        verifyNoInteractions(adapterClient, operationLogService);
    }

    @Test
    void allThreeRolesCanReadSimulatorListEventsAndCommands() {
        for (String role : List.of("CONFIG_ADMIN", "SYSTEM_ADMIN", "OPERATOR")) {
            authenticate(role);
            assertNotNull(controller.list().getData());
            assertNotNull(controller.events("SIM_AUTH").getData());
            assertNotNull(controller.commands("SIM_AUTH").getData());
        }
    }

    @Test
    void unknownRoleCannotAccessSimulatorEndpoints() {
        authenticate("GUEST");
        assertThrows(AccessDeniedException.class, () -> controller.list());
        assertThrows(AccessDeniedException.class, () -> controller.events("SIM_AUTH"));
        assertThrows(AccessDeniedException.class, () -> controller.commands("SIM_AUTH"));
        assertThrows(AccessDeniedException.class,
                () -> controller.online("SIM_AUTH", Map.of("onlineStatus", "ONLINE")));
        assertThrows(AccessDeniedException.class,
                () -> controller.scenario("SIM_AUTH", Map.of("scenarioResult", "SUCCESS")));
        verifyNoInteractions(adapterClient);
    }

    private void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "test-principal", null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean DeviceService deviceService() { return mock(DeviceService.class); }
        @Bean DeviceAgentMapper agentMapper() { return mock(DeviceAgentMapper.class); }
        @Bean DeviceEventService eventService() { return mock(DeviceEventService.class); }
        @Bean DeviceCommandMapper commandMapper() { return mock(DeviceCommandMapper.class); }
        @Bean DeviceAdapterClient adapterClient() { return mock(DeviceAdapterClient.class); }
        @Bean CurrentUser currentUser() { return mock(CurrentUser.class); }
        @Bean OperationLogService operationLogService() { return mock(OperationLogService.class); }
        @Bean SimulatorManagementController controller(
                DeviceService deviceService, DeviceAgentMapper agentMapper,
                DeviceEventService eventService, DeviceCommandMapper commandMapper,
                DeviceAdapterClient adapterClient, CurrentUser currentUser,
                OperationLogService operationLogService) {
            return new SimulatorManagementController(deviceService, agentMapper, eventService, commandMapper,
                    adapterClient, currentUser, operationLogService, new ObjectMapper());
        }
    }
}
