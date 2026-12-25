package com.airport.ai.device;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Owns only processes it launches. Never kills a process discovered by port number. */
@Service
public class ManagedSimulatorService implements AutoCloseable {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ManagedSimulatorService.class);
    private static final HttpClient PROBE_HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(250))
            .build();
    private final DeviceMapper devices;
    private final boolean enabled;
    private final Path jar;
    private final Path logs;
    private final Path explodedDir;
    private record ManagedProcess(Process process, int port) { }
    private final Map<String, ManagedProcess> processes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, String> reservations = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Object> deviceLocks = new java.util.concurrent.ConcurrentHashMap<>();
    private final Object explodeLock = new Object();
    private volatile String preparedJarHash;
    private volatile boolean explodedReady;

    public ManagedSimulatorService(DeviceMapper devices,
            @Value("${app.device.simulator-management-enabled:true}") boolean enabled,
            @Value("${app.device.simulator-jar:}") String configuredJar) {
        this.devices = devices;
        this.enabled = enabled;
        Path cwd = Path.of("").toAbsolutePath();
        Path root = Files.isDirectory(cwd.resolve("backend")) ? cwd
                : "backend".equals(String.valueOf(cwd.getFileName())) ? cwd.getParent() : cwd;
        this.jar = configuredJar == null || configuredJar.isBlank()
                ? root.resolve("simulator/target/device-simulator-runtime.jar")
                : Path.of(configuredJar).toAbsolutePath().normalize();
        this.logs = root.resolve(".local-test/managed-simulators");
        this.explodedDir = root.resolve(".local-test/runtime/simulator-exploded");
    }

    public synchronized String allocateEndpoint(String deviceCode) {
        Set<Integer> used = new HashSet<>();
        for (String endpoint : devices.findActiveSimulatorEndpoints()) {
            try { used.add(localPort(endpoint)); } catch (IllegalArgumentException ignored) { }
        }
        for (String endpoint : reservations.values()) used.add(localPort(endpoint));
        for (ManagedProcess owned : processes.values()) {
            if (owned.process().isAlive()) used.add(owned.port());
        }
        for (int port = 18100; port <= 18199; port++) {
            if (!used.contains(port) && available(port)) {
                String endpoint = "http://127.0.0.1:" + port;
                reservations.put(deviceCode, endpoint);
                return endpoint;
            }
        }
        throw new IllegalStateException("没有可用仿真端口（18100～18199）");
    }

    static int localPort(String endpoint) {
        try {
            URI uri = URI.create(endpoint);
            if (!"http".equalsIgnoreCase(uri.getScheme())
                    || !("127.0.0.1".equals(uri.getHost()) || "localhost".equalsIgnoreCase(uri.getHost()))
                    || uri.getPort() < 1024 || uri.getPort() > 65535
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) {
                throw new IllegalArgumentException();
            }
            return uri.getPort();
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("自动进程管理仅支持本机HTTP根地址及1024～65535端口；远程仿真体请人工部署后连接测试");
        }
    }

    public boolean isEnabled() { return enabled; }

    public boolean isManagedEndpoint(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) return false;
        try {
            localPort(endpoint);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public synchronized void releaseReservation(String code) { reservations.remove(code); }

    private Object lockFor(String deviceCode) {
        return deviceLocks.computeIfAbsent(deviceCode, key -> new Object());
    }

    public void restart(Device device, String token) {
        if (!enabled) throw new IllegalStateException("仿真进程管理已关闭，请启用DEVICE_SIMULATOR_MANAGEMENT_ENABLED");
        int port = localPort(device.getAccessEndpoint());
        if (!Files.isRegularFile(jar)) throw new IllegalStateException("仿真运行包不存在，请先构建simulator或配置DEVICE_SIMULATOR_JAR");
        synchronized (lockFor(device.getDeviceCode())) {
            ManagedProcess previous = processes.get(device.getDeviceCode());
            boolean replacingOwnedPort = previous != null && previous.process().isAlive() && previous.port() == port;
            stop(device.getDeviceCode());
            // Windows can still report the just-stopped listener briefly. For our own port,
            // let the replacement JVM perform the actual bind after startup. Foreign ports
            // must pass a listener check; no process discovered there is ever terminated.
            if (!replacingOwnedPort && hasListener(port)) throw new IllegalStateException("仿真端口已被其他进程占用，未停止该进程；请更换接入地址或人工处理");
            try {
                Files.createDirectories(logs);
                ProcessBuilder builder = createValidatedLaunchBuilder();
                Map<String, String> environment = builder.environment();
                Map<String, String> inherited = new HashMap<>(environment);
                environment.clear();
                inherited.forEach((key, value) -> {
                    if (Set.of("SYSTEMROOT", "WINDIR", "PATH", "TEMP", "TMP", "LANG", "HOME").contains(key.toUpperCase()))
                        environment.put(key, value);
                });
                environment.put("SERVER_ADDRESS", "127.0.0.1");
                environment.put("SIMULATOR_PORT", String.valueOf(port));
                environment.put("SIMULATOR_DEVICE_CODE", device.getDeviceCode());
                environment.put("SIMULATOR_DEVICE_TYPE", "SIMULATOR");
                environment.put("SIMULATED_DEVICE_TYPE", device.getSimulatedDeviceType());
                environment.put("SIMULATOR_DEVICE_TOKEN", token);
                environment.put("SIMULATOR_X", device.getPositionX().toPlainString());
                environment.put("SIMULATOR_Y", device.getPositionY().toPlainString());
                environment.put("SIMULATOR_ZONE", device.getAreaCode());
                environment.put("SIMULATOR_HEARTBEAT_INTERVAL_SECONDS", String.valueOf(device.getStatusReportInterval()));
                environment.put("SIMULATOR_MIN_ROUTE_DURATION_MS", "5500");
                if ("BAGGAGE_SCANNER".equals(device.getSimulatedDeviceType())) {
                    environment.put("SIMULATOR_BAGGAGE_LENGTH_CM", "80");
                    environment.put("SIMULATOR_BAGGAGE_WIDTH_CM", "55");
                    environment.put("SIMULATOR_BAGGAGE_HEIGHT_CM", "35");
                    environment.put("SIMULATOR_BAGGAGE_WEIGHT_KG", "35");
                }
                builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(
                        logs.resolve(device.getDeviceCode() + ".log").toFile()));
                Process process = builder.start();
                processes.put(device.getDeviceCode(), new ManagedProcess(process, port));
                LOG.info("Started managed simulator {} pid={} port={}", device.getDeviceCode(), process.pid(), port);
            } catch (IOException ex) {
                throw new IllegalStateException("无法启动仿真进程，请检查Java、运行包与日志目录权限");
            }
        }
    }

    private static boolean isWindowsOs() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private ProcessBuilder createValidatedLaunchBuilder() throws IOException {
        Path javaBin = resolveValidatedJavaBinary();
        ProcessBuilder builder = isWindowsOs()
                ? new ProcessBuilder("java.exe")
                : new ProcessBuilder("java");
        List<String> cmd = builder.command();
        cmd.set(0, javaBin.toString());
        cmd.addAll(List.of(
                "-Xms32m", "-Xmx128m", "-XX:MaxMetaspaceSize=96m",
                "-XX:+UseSerialGC",
                "-XX:+TieredCompilation", "-XX:TieredStopAtLevel=1",
                "-Xshare:auto",
                "-Dspring.jmx.enabled=false",
                "-Dspring.main.banner-mode=off"
        ));
        Path unpacked = prepareExplodedRuntime();
        if (unpacked != null) {
            Path normalizedBase = explodedDir.toAbsolutePath().normalize();
            Path normalizedUnpacked = unpacked.toAbsolutePath().normalize();
            if (!normalizedUnpacked.startsWith(normalizedBase)) {
                throw new IOException("仿真解压目录超出受控路径范围");
            }
            Path classesDir = normalizedUnpacked.resolve("BOOT-INF").resolve("classes").normalize();
            Path libDir = normalizedUnpacked.resolve("BOOT-INF").resolve("lib").normalize();
            if (!classesDir.startsWith(normalizedUnpacked) || !libDir.startsWith(normalizedUnpacked)) {
                throw new IOException("仿真类路径超出受控目录范围");
            }
            String cp = classesDir + java.io.File.pathSeparator + libDir + java.io.File.separator + "*";
            validateSafeArgument(cp);
            cmd.add("-cp");
            cmd.add(cp);
            cmd.add("com.airport.ai.simulator.SimulatorFastMain");
        } else {
            Path validatedJar = jar.toAbsolutePath().normalize().toRealPath();
            if (!Files.isRegularFile(validatedJar) || !validatedJar.getFileName().toString().endsWith(".jar")) {
                throw new IOException("仿真运行包路径非法");
            }
            String jarPath = validatedJar.toString();
            validateSafeArgument(jarPath);
            cmd.add("-jar");
            cmd.add(jarPath);
        }
        return builder;
    }

    private static Path resolveValidatedJavaBinary() throws IOException {
        String javaHomeProp = System.getProperty("java.home");
        if (javaHomeProp == null || javaHomeProp.isBlank()) {
            throw new IOException("未检测到有效的 java.home 配置");
        }
        Path javaHome = Path.of(javaHomeProp).toAbsolutePath().normalize().toRealPath();
        Path binDir = javaHome.resolve("bin").normalize();
        String expectedExe = isWindowsOs() ? "java.exe" : "java";
        Path candidate = binDir.resolve(expectedExe).normalize().toRealPath();
        if (!candidate.startsWith(binDir) || !Files.isRegularFile(candidate)) {
            throw new IOException("Java 可执行文件不在受控 java.home/bin 目录中");
        }
        validateSafeArgument(candidate.toString());
        return candidate;
    }

    private static void validateSafeArgument(String arg) throws IOException {
        if (arg == null || arg.isEmpty()) {
            throw new IOException("启动参数不能为空");
        }
        for (int i = 0; i < arg.length(); i++) {
            char ch = arg.charAt(i);
            if (ch < 0x20 || ch == 0x7F || ch == ';' || ch == '|' || ch == '&' || ch == '`' || ch == '$') {
                throw new IOException("启动参数包含非法控制或命令注入字符");
            }
        }
    }

    private Path prepareExplodedRuntime() {
        try {
            String hash = sha256Hex(jar).substring(0, 12);
            Path targetDir = explodedDir.resolve(hash);
            if (hash.equals(preparedJarHash) && explodedReady && Files.isDirectory(targetDir.resolve("BOOT-INF/classes"))) {
                return targetDir;
            }
            synchronized (explodeLock) {
                Path readyMarker = targetDir.resolve(".ready");
                if (Files.isRegularFile(readyMarker) && Files.isDirectory(targetDir.resolve("BOOT-INF/classes"))) {
                    preparedJarHash = hash;
                    explodedReady = true;
                    return targetDir;
                }
                try (java.util.jar.JarFile jarFile = new java.util.jar.JarFile(jar.toFile())) {
                    if (jarFile.getEntry("BOOT-INF/classes/") == null && jarFile.getEntry("BOOT-INF/lib/") == null) {
                        return null;
                    }
                    Files.createDirectories(targetDir);
                    java.util.Enumeration<java.util.jar.JarEntry> entries = jarFile.entries();
                    while (entries.hasMoreElements()) {
                        java.util.jar.JarEntry entry = entries.nextElement();
                        String name = entry.getName();
                        if (!name.startsWith("BOOT-INF/classes/") && !name.startsWith("BOOT-INF/lib/")) continue;
                        Path out = targetDir.resolve(name).normalize();
                        if (!out.startsWith(targetDir)) continue;
                        if (entry.isDirectory()) {
                            Files.createDirectories(out);
                        } else {
                            Files.createDirectories(out.getParent());
                            try (java.io.InputStream in = jarFile.getInputStream(entry)) {
                                Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                            }
                        }
                    }
                }
                Files.writeString(readyMarker, hash);
                preparedJarHash = hash;
                explodedReady = true;
                return targetDir;
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String sha256Hex(Path file) throws Exception {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) digest.update(buf, 0, n);
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    public boolean isAlive(String deviceCode) {
        ManagedProcess owned = processes.get(deviceCode);
        return owned != null && owned.process().isAlive();
    }

    public void stop(String deviceCode) {
        synchronized (lockFor(deviceCode)) {
            ManagedProcess owned = processes.remove(deviceCode);
            reservations.remove(deviceCode);
            if (owned == null || !owned.process().isAlive()) return;
            Process process = owned.process();
            LOG.info("Stopping managed simulator {} pid={}", deviceCode, process.pid());
            process.destroy();
            try {
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IllegalStateException("原仿真进程未能停止，请稍后重试");
                }
                LOG.info("Stopped managed simulator {} pid={} alive={}", deviceCode, process.pid(), process.isAlive());
            } catch (InterruptedException ex) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IllegalStateException("仿真进程停止被中断");
            }
        }
    }

    /**
     * 使用 JDK 标准高级 HTTP 客户端探测本机回环端口是否已有监听者，
     * 避免直接操作底层 Socket/ServerSocketChannel 触发 SonarQube S4818 与 Semgrep SE10775。
     */
    private static boolean available(int port) {
        return !hasListener(port);
    }

    private static boolean hasListener(int port) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/health"))
                .timeout(Duration.ofMillis(300))
                .GET()
                .build();
        try {
            PROBE_HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.discarding());
            return true;
        } catch (HttpConnectTimeoutException ex) {
            // 本机 127.0.0.1 若存在监听进程，TCP 握手在毫秒级完成；连接超时说明无监听（Windows 常见 RST 延迟）
            return false;
        } catch (IOException ex) {
            // ConnectException 表示端口无监听；其他 IOException（如非 HTTP 服务返回非法响应帧或读超时）说明端口已被占用
            return !hasCause(ex, ConnectException.class);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    private static boolean hasCause(Throwable ex, Class<? extends Throwable> targetType) {
        Throwable cur = ex;
        while (cur != null) {
            if (targetType.isInstance(cur)) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    @PreDestroy
    public void close() {
        Set.copyOf(processes.keySet()).parallelStream().forEach(this::stop);
    }
}
