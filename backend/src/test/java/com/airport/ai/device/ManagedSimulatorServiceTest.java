package com.airport.ai.device;

import com.airport.ai.testsupport.TestSecurityFixtures;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManagedSimulatorServiceTest {
    @org.junit.jupiter.api.io.TempDir Path temporary;

    @Test void occupiedListenerRemainsAliveWhenRestartIsRejected() throws Exception {
        Path jar = Files.writeString(temporary.resolve("runtime.jar"), "not launched");
        HttpServer listener = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        listener.createContext("/health", exchange -> {
            byte[] body = "ok".getBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        listener.start();
        try (ManagedSimulatorService service = new ManagedSimulatorService(mock(DeviceMapper.class), true, jar.toString())) {
            int port = listener.getAddress().getPort();
            Device device = new Device(); device.setDeviceCode("EXTERNAL");
            device.setAccessEndpoint("http://127.0.0.1:" + port);
            assertThrows(IllegalStateException.class, () -> service.restart(device, TestSecurityFixtures.randomToken("unused-test")));
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
        } finally {
            listener.stop(0);
        }
    }
    @Test void limitsManagementToLocalHttpRootWithExplicitUnprivilegedPort() {
        assertEquals(18100, ManagedSimulatorService.localPort("http://localhost:18100/"));
        try (ManagedSimulatorService service = new ManagedSimulatorService(mock(DeviceMapper.class), true, "missing.jar")) {
            assertTrue(service.isManagedEndpoint("http://127.0.0.1:18100"));
            assertTrue(service.isManagedEndpoint("http://localhost:18101/"));
            assertFalse(service.isManagedEndpoint(TestSecurityFixtures.httpEndpoint(10, 0, 0, 5, 18100)));
            assertFalse(service.isManagedEndpoint(null));
        }
        for (String endpoint : List.of("http://example.com:18100", "https://127.0.0.1:18100", "http://127.0.0.1",
                "http://127.0.0.1:80", TestSecurityFixtures.httpEndpointWithUserInfo("u", TestSecurityFixtures.randomToken("p"), 18100),
                "http://127.0.0.1:18100/path", "file:///tmp"))
            assertThrows(IllegalArgumentException.class, () -> ManagedSimulatorService.localPort(endpoint), endpoint);
    }

    @Test void skipsDatabaseEndpointsAndKeepsConcurrentReservationsDistinct() {
        DeviceMapper mapper = mock(DeviceMapper.class);
        when(mapper.findActiveSimulatorEndpoints()).thenReturn(List.of("http://localhost:18100"));
        try (ManagedSimulatorService service = new ManagedSimulatorService(mapper, true, "missing.jar")) {
            String first = service.allocateEndpoint("A"); String second = service.allocateEndpoint("B");
            assertNotEquals(first, second); assertNotEquals("http://127.0.0.1:18100", first);
        }
    }
}
