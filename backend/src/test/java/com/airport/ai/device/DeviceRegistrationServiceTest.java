package com.airport.ai.device;

import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.BusinessException;
import com.airport.ai.device.dto.CreateDeviceRequest;
import com.airport.ai.device.dto.DeviceView;
import com.airport.ai.testsupport.TestSecurityFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DeviceRegistrationServiceTest {
    final DeviceService devices = mock(DeviceService.class);
    final DeviceMapper mapper = mock(DeviceMapper.class);
    final DeviceAgentMapper agents = mock(DeviceAgentMapper.class);
    final DeviceCredentialService credentials = mock(DeviceCredentialService.class);
    final ManagedSimulatorService simulators = mock(ManagedSimulatorService.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final DeviceRegistrationService service = new DeviceRegistrationService(devices, mapper, agents, credentials,
            simulators, events, mock(OperationLogService.class));
    final User operator = new User();

    Device device(boolean simulator) {
        Device d = new Device(); d.setId(1L); d.setDeviceCode("AUTO_1"); d.setIsSimulator(simulator);
        when(devices.getByCode("AUTO_1")).thenReturn(d);
        when(mapper.findByDeviceCodeForUpdate("AUTO_1")).thenReturn(Optional.of(d));
        return d;
    }

    @Test void createsTokenAndSchedulesSimulatorAfterRegistrationWithoutPlaintextInView() throws Exception {
        Device d = device(true);
        d.setDeviceTokenHash("hash"); d.setDeviceTokenCiphertext("encrypted");
        when(devices.create(any(), any())).thenReturn(d);
        when(simulators.allocateEndpoint("AUTO_1")).thenReturn("http://127.0.0.1:18100");
        CreateDeviceRequest request = new CreateDeviceRequest(); request.setDeviceCode("AUTO_1"); request.setIsSimulator(true);
        Device saved = service.create(request, operator);
        assertEquals("http://127.0.0.1:18100", request.getAccessEndpoint());
        assertEquals("device-token:AUTO_1", request.getAccessCredentialRef());
        verify(credentials).rotate("AUTO_1");
        verify(events).publishEvent(any(DeviceOnboardingRequestedEvent.class));
        assertEquals("PENDING", saved.getOnboardingStatus());
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(DeviceView.from(saved));
        assertFalse(json.contains("encrypted")); assertFalse(json.contains("\"hash\""));
        assertTrue(json.contains("\"deviceTokenConfigured\":true"));
    }

    @Test void physicalDeviceGetsTokenWithoutStartingSimulator() {
        Device d = device(false); when(devices.create(any(), any())).thenReturn(d);
        CreateDeviceRequest request = new CreateDeviceRequest(); request.setIsSimulator(false);
        service.create(request, operator);
        verify(credentials).rotate("AUTO_1"); verifyNoInteractions(events, simulators);
    }

    @Test void busyDeviceRejectsRotationAndRestartWithoutChangingToken() {
        Device d = device(true);
        DeviceAgent agent = new DeviceAgent(); agent.setCurrentTaskId(99L);
        when(agents.findByDeviceId(d.getId())).thenReturn(Optional.of(agent));
        assertThrows(BusinessException.class, () -> service.rotate("AUTO_1", operator));
        assertThrows(BusinessException.class, () -> service.retry("AUTO_1", operator));
        verifyNoInteractions(credentials, events, simulators);
    }

    @Test void activeAssignmentAlsoRejectsRestartEvenIfAgentLooksIdle() {
        Device d = device(true);
        DeviceAgent agent = new DeviceAgent(); agent.setId(8L);
        when(agents.findByDeviceId(d.getId())).thenReturn(Optional.of(agent));
        when(agents.countActiveTaskAssignments(8L)).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.retry("AUTO_1", operator));
        verifyNoInteractions(credentials, events);
    }

    @Test void retryReusesTokenAndTakesExistingAgentOutOfSchedulingBeforeRestart() {
        Device d = device(true); d.setDeviceTokenCiphertext("encrypted");
        when(credentials.hasUsableToken(d)).thenReturn(true);
        DeviceAgent agent = new DeviceAgent(); agent.setId(8L); agent.setOnlineStatus("ONLINE");
        when(agents.findByDeviceId(d.getId())).thenReturn(Optional.of(agent));
        when(agents.findByIdForUpdate(8L)).thenReturn(Optional.of(agent));
        service.retry("AUTO_1", operator);
        verify(credentials, never()).rotate(any());
        assertEquals("DISABLED", agent.getAgentStatus()); assertEquals("OFFLINE", agent.getOnlineStatus());
        verify(events).publishEvent(any(DeviceOnboardingRequestedEvent.class));
    }

    @Test void retryAutoReissuesWhenTokenCannotBeDecrypted() {
        Device d = device(true); d.setDeviceStatus("ACTIVE"); d.setDeviceTokenCiphertext("stale-encrypted");
        when(credentials.hasUsableToken(d)).thenReturn(false);
        service.retry("AUTO_1", operator);
        verify(credentials).rotate("AUTO_1");
        verify(events).publishEvent(any(DeviceOnboardingRequestedEvent.class));
    }

    @Test void syncManagedSimulatorsHandlesReissueAndSkipsBusyRemoteAndAlive() {
        when(simulators.isEnabled()).thenReturn(true);
        when(credentials.isEncryptionKeyConfigured()).thenReturn(true);

        Device idle = new Device(); idle.setId(1L); idle.setDeviceCode("SIM_IDLE");
        idle.setIsSimulator(true); idle.setDeviceStatus("ACTIVE"); idle.setAccessEndpoint("http://127.0.0.1:18100");
        when(simulators.isManagedEndpoint("http://127.0.0.1:18100")).thenReturn(true);
        when(credentials.hasUsableToken(idle)).thenReturn(true);
        when(mapper.findByDeviceCodeForUpdate("SIM_IDLE")).thenReturn(Optional.of(idle));

        Device corrupt = new Device(); corrupt.setId(2L); corrupt.setDeviceCode("SIM_CORRUPT");
        corrupt.setIsSimulator(true); corrupt.setDeviceStatus("ACTIVE"); corrupt.setAccessEndpoint("http://127.0.0.1:18101");
        when(simulators.isManagedEndpoint("http://127.0.0.1:18101")).thenReturn(true);
        when(credentials.hasUsableToken(corrupt)).thenReturn(false);
        when(mapper.findByDeviceCodeForUpdate("SIM_CORRUPT")).thenReturn(Optional.of(corrupt));

        Device busy = new Device(); busy.setId(3L); busy.setDeviceCode("SIM_BUSY");
        busy.setIsSimulator(true); busy.setDeviceStatus("ACTIVE"); busy.setAccessEndpoint("http://127.0.0.1:18102");
        when(simulators.isManagedEndpoint("http://127.0.0.1:18102")).thenReturn(true);
        when(mapper.findByDeviceCodeForUpdate("SIM_BUSY")).thenReturn(Optional.of(busy));
        DeviceAgent busyAgent = new DeviceAgent(); busyAgent.setId(30L); busyAgent.setCurrentTaskId(99L);
        when(agents.findByDeviceId(3L)).thenReturn(Optional.of(busyAgent));

        String remoteEndpoint = TestSecurityFixtures.httpEndpoint(10, 0, 0, 5, 8080);
        Device remote = new Device(); remote.setId(4L); remote.setDeviceCode("SIM_REMOTE");
        remote.setIsSimulator(true); remote.setDeviceStatus("ACTIVE"); remote.setAccessEndpoint(remoteEndpoint);
        when(simulators.isManagedEndpoint(remoteEndpoint)).thenReturn(false);

        Device alive = new Device(); alive.setId(5L); alive.setDeviceCode("SIM_ALIVE");
        alive.setIsSimulator(true); alive.setDeviceStatus("ACTIVE"); alive.setAccessEndpoint("http://127.0.0.1:18103");
        when(simulators.isManagedEndpoint("http://127.0.0.1:18103")).thenReturn(true);
        when(simulators.isAlive("SIM_ALIVE")).thenReturn(true);

        when(mapper.findActiveSimulators()).thenReturn(java.util.List.of(idle, corrupt, busy, remote, alive));

        var result = service.syncManagedSimulators(false, true, operator, "STARTUP_SELF_HEAL");
        assertEquals(5, result.total());
        assertEquals(2, result.queued());
        assertEquals(1, result.reissued());
        assertEquals(3, result.skipped());
        verify(credentials, never()).rotate("SIM_IDLE");
        verify(credentials).rotate("SIM_CORRUPT");
        verify(credentials, never()).rotate("SIM_BUSY");
        verify(events, times(2)).publishEvent(any(DeviceOnboardingRequestedEvent.class));
    }

    @Test void syncOnStartupSkipsGracefullyWhenEncryptionKeyMissing() {
        when(simulators.isEnabled()).thenReturn(true);
        when(credentials.isEncryptionKeyConfigured()).thenReturn(false);
        var result = service.syncOnStartup(false);
        assertEquals(0, result.total());
        verifyNoInteractions(mapper, events);
    }

    @Test void concurrentOnboardingAndArchivedAgentAreRejected() {
        Device d = device(true); d.setOnboardingStatus("CONNECTING");
        assertThrows(BusinessException.class, () -> service.retry("AUTO_1", operator));
        d.setOnboardingStatus("FAILED");
        DeviceAgent agent = new DeviceAgent(); agent.setAgentStatus("ARCHIVED");
        when(agents.findByDeviceId(d.getId())).thenReturn(Optional.of(agent));
        assertThrows(BusinessException.class, () -> service.retry("AUTO_1", operator));
        verifyNoInteractions(credentials, events);
    }

    @Test void reactivatingInactiveManagedSimulatorWithFailedConnectionTestQueuesOnboarding() {
        Device d = device(true);
        d.setDeviceStatus("INACTIVE");
        d.setConnectionTestStatus("FAILED");
        d.setOnboardingStatus("FAILED");
        d.setAccessEndpoint("http://127.0.0.1:18104");
        when(simulators.isEnabled()).thenReturn(true);
        when(simulators.isManagedEndpoint("http://127.0.0.1:18104")).thenReturn(true);
        when(credentials.hasUsableToken(d)).thenReturn(true);
        DeviceAgent agent = new DeviceAgent();
        agent.setId(8L);
        agent.setAgentStatus("DISABLED");
        agent.setOnlineStatus("OFFLINE");
        when(agents.findByDeviceId(d.getId())).thenReturn(Optional.of(agent));
        when(agents.findByIdForUpdate(8L)).thenReturn(Optional.of(agent));

        service.updateStatus("AUTO_1", "ACTIVE", operator);

        verify(devices).activateForManagedOnboarding(d.getId(), operator);
        verify(devices, never()).updateStatus(any(), any(), any());
        verify(credentials, never()).rotate(any());
        assertEquals("ACTIVE", d.getDeviceStatus());
        assertEquals("PENDING", d.getOnboardingStatus());
        assertEquals("DISABLED", agent.getAgentStatus());
        verify(events).publishEvent(any(DeviceOnboardingRequestedEvent.class));
    }

    @Test void reactivatingInactiveManagedSimulatorAutoReissuesUnusableToken() {
        Device d = device(true);
        d.setDeviceStatus("INACTIVE");
        d.setConnectionTestStatus("UNTESTED");
        d.setAccessEndpoint("http://127.0.0.1:18104");
        when(simulators.isEnabled()).thenReturn(true);
        when(simulators.isManagedEndpoint("http://127.0.0.1:18104")).thenReturn(true);
        when(credentials.hasUsableToken(d)).thenReturn(false);

        service.updateStatus("AUTO_1", "ACTIVE", operator);

        verify(devices).activateForManagedOnboarding(d.getId(), operator);
        verify(credentials).rotate("AUTO_1");
        verify(events).publishEvent(any(DeviceOnboardingRequestedEvent.class));
    }

    @Test void reactivatingPhysicalOrRemoteDeviceDelegatesToStandardStatusCheck() {
        Device d = device(false);
        d.setDeviceStatus("INACTIVE");
        d.setConnectionTestStatus("FAILED");
        when(simulators.isEnabled()).thenReturn(true);

        service.updateStatus("AUTO_1", "ACTIVE", operator);

        verify(devices).updateStatus(d.getId(), "ACTIVE", operator);
        verify(devices, never()).activateForManagedOnboarding(any(), any());
        verifyNoInteractions(events);
    }

    @Test void disablingManagedSimulatorDelegatesToDeviceServiceWithoutOnboarding() {
        Device d = device(true);
        d.setDeviceStatus("ACTIVE");
        d.setAccessEndpoint("http://127.0.0.1:18104");

        service.updateStatus("AUTO_1", "INACTIVE", operator);

        verify(devices).updateStatus(d.getId(), "INACTIVE", operator);
        verifyNoInteractions(events);
    }
}
