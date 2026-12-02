package com.airport.ai.simulator;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight standalone entrypoint for device-simulator-runtime using JDK HttpServer.
 * Preserves 100% HTTP/JSON protocol parity with SimulatorController while avoiding
 * per-process Tomcat + Spring Boot autoconfiguration overhead when launching 20 simulators.
 */
public final class SimulatorFastMain {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public record RunningSimulator(HttpServer server, ScheduledExecutorService scheduler, SimulatorRuntime runtime)
            implements AutoCloseable {
        public int port() {
            return server.getAddress().getPort();
        }

        @Override
        public void close() {
            scheduler.shutdownNow();
            server.stop(0);
        }
    }

    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        RunningSimulator running = start(System.getenv());
        Runtime.getRuntime().addShutdownHook(new Thread(running::close, "simulator-shutdown"));
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        System.out.printf("%s INFO SimulatorFastMain : Started simulator port=%d in %d ms%n",
                OffsetDateTime.now(), running.port(), elapsedMs);
    }

    public static RunningSimulator start(Map<String, String> env) throws IOException {
        SimulatorProperties props = buildProperties(env);
        int port = Integer.parseInt(get(env, "SIMULATOR_PORT", "8091"));
        String bindHost = get(env, "SERVER_ADDRESS", "0.0.0.0");

        SimulatorRuntime runtime = new SimulatorRuntime(props, List.of(
                new SmartDisplayDriver(),
                new BaggageScannerDriver(props),
                new FlightDelayBoardDriver(),
                new MobileRobotDriver(props)
        ));
        runtime.restoreConfiguredBinding();

        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "sim-heartbeat");
            t.setDaemon(true);
            return t;
        });
        int interval = Math.max(5, props.getHeartbeatIntervalSeconds());
        scheduler.scheduleWithFixedDelay(runtime::heartbeat, interval, interval, TimeUnit.SECONDS);

        HttpServer server = HttpServer.create(new InetSocketAddress(bindHost, port), 64);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "sim-http");
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/device-api/v1", exchange -> handle(exchange, runtime));
        server.start();
        return new RunningSimulator(server, scheduler, runtime);
    }

    static SimulatorProperties buildProperties(Map<String, String> env) {
        SimulatorProperties p = new SimulatorProperties();
        p.setDeviceCode(get(env, "SIMULATOR_DEVICE_CODE", p.getDeviceCode()));
        p.setDeviceType(get(env, "SIMULATOR_DEVICE_TYPE", p.getDeviceType()));
        p.setSimulatedDeviceType(get(env, "SIMULATED_DEVICE_TYPE", p.getSimulatedDeviceType()));
        p.setToken(get(env, "SIMULATOR_DEVICE_TOKEN", p.getToken()));
        p.setAgentCode(get(env, "SIMULATOR_AGENT_CODE", p.getAgentCode()));
        p.setPlatformReportUrl(get(env, "SIMULATOR_REPORT_URL", p.getPlatformReportUrl()));
        p.setHeartbeatIntervalSeconds(Integer.parseInt(get(env, "SIMULATOR_HEARTBEAT_INTERVAL_SECONDS",
                String.valueOf(p.getHeartbeatIntervalSeconds()))));
        p.setHeartbeatTimeoutSeconds(Integer.parseInt(get(env, "SIMULATOR_HEARTBEAT_TIMEOUT_SECONDS",
                String.valueOf(p.getHeartbeatTimeoutSeconds()))));
        p.setExecutionDelayMilliseconds(Integer.parseInt(get(env, "SIMULATOR_EXECUTION_DELAY_MS",
                String.valueOf(p.getExecutionDelayMilliseconds()))));
        p.setMinRouteDurationMs(Integer.parseInt(get(env, "SIMULATOR_MIN_ROUTE_DURATION_MS",
                String.valueOf(p.getMinRouteDurationMs()))));
        p.setScenarioResult(get(env, "SIMULATOR_SCENARIO_RESULT", p.getScenarioResult()));
        p.setX(new BigDecimal(get(env, "SIMULATOR_X", p.getX().toPlainString())));
        p.setY(new BigDecimal(get(env, "SIMULATOR_Y", p.getY().toPlainString())));
        p.setZone(get(env, "SIMULATOR_ZONE", p.getZone()));
        p.setBaggageLengthCm(Double.parseDouble(get(env, "SIMULATOR_BAGGAGE_LENGTH_CM",
                String.valueOf(p.getBaggageLengthCm()))));
        p.setBaggageWidthCm(Double.parseDouble(get(env, "SIMULATOR_BAGGAGE_WIDTH_CM",
                String.valueOf(p.getBaggageWidthCm()))));
        p.setBaggageHeightCm(Double.parseDouble(get(env, "SIMULATOR_BAGGAGE_HEIGHT_CM",
                String.valueOf(p.getBaggageHeightCm()))));
        p.setBaggageWeightKg(Double.parseDouble(get(env, "SIMULATOR_BAGGAGE_WEIGHT_KG",
                String.valueOf(p.getBaggageWeightKg()))));
        return p;
    }

    private static String get(Map<String, String> env, String key, String fallback) {
        String v = env.get(key);
        return (v == null || v.isEmpty()) ? fallback : v;
    }

    private static void handle(HttpExchange exchange, SimulatorRuntime runtime) throws IOException {
        try {
            if (!authenticated(exchange, runtime)) {
                sendError(exchange, 401, "设备令牌无效");
                return;
            }
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            String sub = path.startsWith("/device-api/v1") ? path.substring("/device-api/v1".length()) : path;
            Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());

            if ("GET".equalsIgnoreCase(method) && "/health".equals(sub)) {
                String nonce = query.get("nonce");
                if (nonce == null) {
                    sendError(exchange, 400, "缺少nonce参数");
                    return;
                }
                sendJson(exchange, 200, runtime.health(nonce));
                return;
            }

            if ("POST".equalsIgnoreCase(method)) {
                if (sub.startsWith("/agents/")) {
                    String rest = sub.substring("/agents/".length());
                    int slash = rest.indexOf('/');
                    if (slash > 0) {
                        String agentCode = URLDecoder.decode(rest.substring(0, slash), StandardCharsets.UTF_8);
                        String action = rest.substring(slash);
                        if ("/binding".equals(action)) {
                            SimulatorProtocol.BindingRequest req = readJson(exchange, SimulatorProtocol.BindingRequest.class);
                            runtime.bind(agentCode, req);
                            sendJson(exchange, 200, Map.of("status", "BOUND", "agentCode", agentCode));
                            return;
                        }
                        if ("/commands".equals(action)) {
                            SimulatorProtocol.Command cmd = readJson(exchange, SimulatorProtocol.Command.class);
                            if (!agentCode.equals(runtime.agentCode())) {
                                sendError(exchange, 409, "设备尚未绑定该代理");
                                return;
                            }
                            if (!runtime.isOnline() && !"TASK_CANCEL".equals(cmd.commandType())) {
                                sendError(exchange, 409, "仿真体已停止，不能接收业务命令");
                                return;
                            }
                            runtime.accept(cmd);
                            sendJson(exchange, 200, Map.of("status", "RECEIVED", "commandId", cmd.commandId()));
                            return;
                        }
                        if ("/capability-test".equals(action)) {
                            Map<String, Object> body = readJson(exchange, new TypeReference<>() {});
                            if (!agentCode.equals(runtime.agentCode())) {
                                sendError(exchange, 409, "设备未绑定该代理");
                                return;
                            }
                            sendJson(exchange, 200, runtime.testCapability(body));
                            return;
                        }
                    }
                }
                switch (sub) {
                    case "/control/online" -> {
                        boolean value = parseRequiredBoolean(query.get("value"), "value");
                        runtime.setOnline(value);
                        sendJson(exchange, 200, Map.of("onlineStatus", value ? "ONLINE" : "OFFLINE"));
                        return;
                    }
                    case "/control/location" -> {
                        SimulatorProtocol.Location loc = readJson(exchange, SimulatorProtocol.Location.class);
                        runtime.updateLocation(loc);
                        sendJson(exchange, 200, Map.of("location",
                                Map.of("x", loc.x(), "y", loc.y(), "zone", loc.zone())));
                        return;
                    }
                    case "/control/scenario" -> {
                        Map<String, String> body = readJson(exchange, new TypeReference<>() {});
                        String value = body.get("scenarioResult");
                        runtime.setScenarioResult(value);
                        sendJson(exchange, 200, Map.of("scenarioResult", value));
                        return;
                    }
                    case "/control/heartbeat" -> {
                        boolean value = parseRequiredBoolean(query.get("value"), "value");
                        runtime.setHeartbeatEnabled(value);
                        sendJson(exchange, 200, Map.of("heartbeatEnabled", value));
                        return;
                    }
                    case "/control/delay" -> {
                        String raw = query.get("milliseconds");
                        if (raw == null) throw new IllegalArgumentException("缺少milliseconds参数");
                        int ms = Integer.parseInt(raw);
                        runtime.setExecutionDelay(ms);
                        sendJson(exchange, 200, Map.of("milliseconds", ms));
                        return;
                    }
                    case "/control/baggage-sample" -> {
                        Map<String, String> body = readJson(exchange, new TypeReference<>() {});
                        sendJson(exchange, 200, runtime.setBaggageSample(body.get("sample")));
                        return;
                    }
                    default -> { }
                }
            }
            sendError(exchange, 404, "Not Found");
        } catch (IllegalArgumentException ex) {
            sendError(exchange, 400, ex.getMessage() == null ? "请求参数错误" : ex.getMessage());
        } catch (IllegalStateException ex) {
            sendError(exchange, 409, ex.getMessage() == null ? "设备状态冲突" : ex.getMessage());
        } catch (Exception ex) {
            sendError(exchange, 400, ex.getMessage() == null ? "请求解析失败" : ex.getMessage());
        } finally {
            exchange.close();
        }
    }

    private static boolean authenticated(HttpExchange exchange, SimulatorRuntime runtime) {
        String expected = runtime.token();
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        return expected != null && !expected.isBlank() && ("Bearer " + expected).equals(auth);
    }

    private static boolean parseRequiredBoolean(String raw, String field) {
        if ("true".equalsIgnoreCase(raw)) return true;
        if ("false".equalsIgnoreCase(raw)) return false;
        throw new IllegalArgumentException(field + "必须为true或false");
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) return map;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            } else if (!pair.isEmpty()) {
                map.put(URLDecoder.decode(pair, StandardCharsets.UTF_8), "");
            }
        }
        return map;
    }

    private static <T> T readJson(HttpExchange exchange, Class<T> type) throws IOException {
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        return MAPPER.readValue(bytes, type);
    }

    private static <T> T readJson(HttpExchange exchange, TypeReference<T> type) throws IOException {
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        return MAPPER.readValue(bytes, type);
    }

    private static void sendJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void sendError(HttpExchange exchange, int status, String message) throws IOException {
        sendJson(exchange, status, Map.of(
                "timestamp", OffsetDateTime.now().toString(),
                "status", status,
                "message", message
        ));
    }
}
