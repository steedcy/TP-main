package com.airport.ai.simulator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SimulatorFastMainTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final RestTemplate http = new RestTemplate();

    @Test
    void fastServerMatchesControllerProtocolAndReportsImmediateHeartbeatOnBind() throws Exception {
        BlockingQueue<Map<String, Object>> reports = new LinkedBlockingQueue<>();
        HttpServer reportServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        reportServer.createContext("/device-api/v1/agents/AGT-FAST-1/report", exchange -> {
            byte[] raw = exchange.getRequestBody().readAllBytes();
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = mapper.readValue(new String(raw, StandardCharsets.UTF_8), Map.class);
            reports.add(parsed);
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        reportServer.start();

        Map<String, String> env = Map.of(
                "SERVER_ADDRESS", "127.0.0.1",
                "SIMULATOR_PORT", "0",
                "SIMULATOR_DEVICE_CODE", "SIM_FAST_01",
                "SIMULATOR_DEVICE_TYPE", "SIMULATOR",
                "SIMULATED_DEVICE_TYPE", "SMART_DISPLAY",
                "SIMULATOR_DEVICE_TOKEN", "fast-secret-token",
                "SIMULATOR_EXECUTION_DELAY_MS", "5",
                "SIMULATOR_HEARTBEAT_INTERVAL_SECONDS", "15"
        );

        try (SimulatorFastMain.RunningSimulator sim = SimulatorFastMain.start(env)) {
            String base = "http://127.0.0.1:" + sim.port() + "/device-api/v1";

            // 1. Unauthorized without valid token
            assertThrows(HttpClientErrorException.Unauthorized.class,
                    () -> http.getForEntity(base + "/health?nonce=n1", Map.class));

            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth("fast-secret-token");
            headers.setContentType(MediaType.APPLICATION_JSON);

            // 2. Health check
            var health = http.exchange(base + "/health?nonce=n1", HttpMethod.GET,
                    new HttpEntity<>(headers), Map.class);
            assertEquals(HttpStatus.OK, health.getStatusCode());
            assertEquals("SIM_FAST_01", health.getBody().get("deviceCode"));
            assertEquals("n1", health.getBody().get("nonce"));

            // 3. Binding + immediate async STATUS heartbeat (< 1s despite 15s interval)
            var bindReq = new SimulatorProtocol.BindingRequest("SIM_FAST_01", "AGT-FAST-1",
                    "http://127.0.0.1:" + reportServer.getAddress().getPort() + "/device-api/v1/agents/AGT-FAST-1/report",
                    15, 30);
            var bound = http.postForEntity(base + "/agents/AGT-FAST-1/binding",
                    new HttpEntity<>(bindReq, headers), Map.class);
            assertEquals(HttpStatus.OK, bound.getStatusCode());
            Map<String, Object> immediateStatus = reports.poll(2, TimeUnit.SECONDS);
            assertNotNull(immediateStatus, "Binding should emit an immediate STATUS heartbeat");
            assertEquals("STATUS", immediateStatus.get("reportType"));

            // 4. Capability test & TASK_ACCEPT + EXECUTE_CAPABILITY
            var capTest = http.postForEntity(base + "/agents/AGT-FAST-1/capability-test",
                    new HttpEntity<>(Map.of("commandId", "CT-1", "capabilityType", "CAP_SIM_STATUS", "inputParams", Map.of()), headers),
                    Map.class);
            assertEquals("SUCCESS", capTest.getBody().get("result"));

            var accept = new SimulatorProtocol.Command("CMD-FAST-1", "TASK_ACCEPT", 0, "TASK-1", 1,
                    "CAP_INFO_DISPLAY", Map.of(), null, null);
            http.postForEntity(base + "/agents/AGT-FAST-1/commands", new HttpEntity<>(accept, headers), Map.class);

            var exec = new SimulatorProtocol.Command("CMD-FAST-1", "EXECUTE_CAPABILITY", 0, "TASK-1", 1,
                    "CAP_INFO_DISPLAY", Map.of("contentType", "TEXT", "contentData", "Hello", "displayDuration", 10), null, null);
            http.postForEntity(base + "/agents/AGT-FAST-1/commands", new HttpEntity<>(exec, headers), Map.class);

            boolean gotFeedback = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (System.nanoTime() < deadline) {
                Map<String, Object> r = reports.poll(100, TimeUnit.MILLISECONDS);
                if (r != null && "EXECUTION_FEEDBACK".equals(r.get("reportType"))) {
                    gotFeedback = true;
                    break;
                }
            }
            assertTrue(gotFeedback);

            // 5. Control endpoints & 409 conflict when offline
            http.postForEntity(base + "/control/online?value=false", new HttpEntity<>(headers), Map.class);
            assertThrows(HttpClientErrorException.Conflict.class, () -> http.postForEntity(
                    base + "/agents/AGT-FAST-1/commands",
                    new HttpEntity<>(new SimulatorProtocol.Command("CMD-OFF", "TASK_ACCEPT", 0, "TASK-2", 1, "CAP_INFO_DISPLAY", Map.of(), null, null), headers),
                    Map.class));
        } finally {
            reportServer.stop(0);
        }
    }
}
