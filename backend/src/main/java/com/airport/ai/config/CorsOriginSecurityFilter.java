package com.airport.ai.config;

import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsProcessor;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.cors.DefaultCorsProcessor;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 跨域源白名单校验与拦截过滤器（对应SRS_NF004、TC-003、TC-085）。
 * 严格限制可信 Origin 白名单，拦截未知外部源发起的跨域预检与跨域读写请求，防止 CSRF/CORS 跨域越权调用。
 */
@Component
public class CorsOriginSecurityFilter extends OncePerRequestFilter {

    private static final List<String> ALLOWED_METHODS_LIST = List.of(
            "GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"
    );
    private static final List<String> ALLOWED_HEADERS_LIST = List.of(
            "Authorization", "Content-Type", "X-Device-Token", "X-Requested-With", "Accept", "Origin"
    );
    private static final long MAX_AGE_SECONDS = 3600L;

    private final ObjectMapper objectMapper;
    private final OperationLogService operationLogService;
    private final Map<String, String> allowedOrigins;
    private final boolean allowLocalhostPatterns;
    private final CorsProcessor corsProcessor;
    private final CorsConfiguration corsConfiguration;

    @Autowired
    public CorsOriginSecurityFilter(
            ObjectMapper objectMapper,
            @Autowired(required = false) OperationLogService operationLogService,
            @Value("${app.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173,http://localhost:8080,http://127.0.0.1:8080}") String allowedOriginsConfig,
            @Value("${app.cors.allow-localhost-patterns:true}") boolean allowLocalhostPatterns) {
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.operationLogService = operationLogService;
        this.allowedOrigins = parseAllowedOrigins(allowedOriginsConfig);
        this.allowLocalhostPatterns = allowLocalhostPatterns;
        this.corsProcessor = new DefaultCorsProcessor();
        this.corsConfiguration = buildCorsConfiguration(this.allowedOrigins, allowLocalhostPatterns);
    }

    private static CorsConfiguration buildCorsConfiguration(Map<String, String> allowedOrigins, boolean allowLocalhostPatterns) {
        CorsConfiguration config = new CorsConfiguration();
        List<String> originPatterns = new ArrayList<>(allowedOrigins.values());
        if (allowLocalhostPatterns) {
            originPatterns.add("http://localhost:[*]");
            originPatterns.add("https://localhost:[*]");
            originPatterns.add("http://127.0.0.1:[*]");
            originPatterns.add("https://127.0.0.1:[*]");
            originPatterns.add("http://[::1]:[*]");
            originPatterns.add("https://[::1]:[*]");
        }
        config.setAllowedOriginPatterns(originPatterns);
        config.setAllowedMethods(ALLOWED_METHODS_LIST);
        config.setAllowedHeaders(ALLOWED_HEADERS_LIST);
        config.setAllowCredentials(true);
        config.setMaxAge(MAX_AGE_SECONDS);
        return config;
    }

    public CorsOriginSecurityFilter(ObjectMapper objectMapper, OperationLogService operationLogService) {
        this(objectMapper, operationLogService,
                "http://localhost:5173,http://127.0.0.1:5173,http://localhost:8080,http://127.0.0.1:8080",
                true);
    }

    private static Map<String, String> parseAllowedOrigins(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !containsControlChars(s))
                .forEach(entry -> {
                    String normalized = normalizeOriginString(entry);
                    result.putIfAbsent(normalized, normalized);
                });
        return Map.copyOf(result);
    }

    private static String normalizeOriginString(String origin) {
        String trimmed = origin.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin == null || origin.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }

        if (!isAllowedOrigin(origin, request)) {
            recordDeniedOriginIfPossible(request);
            HttpSecurityResponseWriter.writeErrorJson(
                    objectMapper,
                    request,
                    response,
                    HttpServletResponse.SC_FORBIDDEN,
                    ErrorCode.FORBIDDEN.getCode(),
                    "跨域请求源未授权"
            );
            return;
        }

        // 交由 Spring 标准 DefaultCorsProcessor 统一写入 CORS 响应头，避免业务代码直接将请求头派生值写入 response.setHeader（CWE-113）
        corsProcessor.processRequest(corsConfiguration, request, response);
        if (CorsUtils.isPreFlightRequest(request) || HttpMethod.OPTIONS.matches(request.getMethod())) {
            if (response.getStatus() < HttpServletResponse.SC_BAD_REQUEST) {
                response.setStatus(HttpServletResponse.SC_OK);
            }
            return;
        }

        filterChain.doFilter(request, response);
    }

    public boolean isAllowedOrigin(String origin, HttpServletRequest request) {
        return resolveAllowedOrigin(origin, request) != null;
    }

    /**
     * 校验 Origin 并返回由受信任配置或严格解析重建的规范源字符串，
     * 杜绝将未经净化的请求头直接回写至 Access-Control-Allow-Origin（CWE-113）。
     */
    private String resolveAllowedOrigin(String origin, HttpServletRequest request) {
        if (origin == null || containsControlChars(origin)) {
            return null;
        }
        String trimmed = origin.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed) || "*".equals(trimmed)) {
            return null;
        }

        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            return null;
        }

        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null) {
            return null;
        }
        String canonicalScheme;
        if ("http".equalsIgnoreCase(scheme)) {
            canonicalScheme = "http";
        } else if ("https".equalsIgnoreCase(scheme)) {
            canonicalScheme = "https";
        } else {
            return null;
        }
        if (uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            return null;
        }
        String rawPath = uri.getRawPath();
        if (rawPath != null && !rawPath.isEmpty() && !"/".equals(rawPath)) {
            return null;
        }

        int port = uri.getPort();
        if (port < -1 || port == 0 || port > 65535) {
            return null;
        }

        String normalized = normalizeOriginString(trimmed);
        String whitelisted = allowedOrigins.get(normalized);
        if (whitelisted != null) {
            return whitelisted;
        }

        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (allowLocalhostPatterns) {
            String canonicalLoopback = canonicalLoopbackHost(lowerHost);
            if (canonicalLoopback != null) {
                return buildCanonicalOrigin(canonicalScheme, canonicalLoopback, port);
            }
        }

        if (isSameOrigin(canonicalScheme, lowerHost, port, request)) {
            String serverHost = sanitizeHostname(request.getServerName());
            if (serverHost != null) {
                return buildCanonicalOrigin(canonicalScheme, serverHost, port);
            }
        }

        return null;
    }

    private static String canonicalLoopbackHost(String lowerHost) {
        if ("localhost".equals(lowerHost)) {
            return "localhost";
        }
        if ("127.0.0.1".equals(lowerHost)) {
            return "127.0.0.1";
        }
        if ("[::1]".equals(lowerHost) || "::1".equals(lowerHost)) {
            return "[::1]";
        }
        return null;
    }

    private static String buildCanonicalOrigin(String canonicalScheme, String canonicalHost, int port) {
        StringBuilder sb = new StringBuilder(canonicalScheme).append("://").append(canonicalHost);
        if (port > 0) {
            sb.append(':').append(port);
        }
        String rebuilt = sb.toString();
        return containsControlChars(rebuilt) ? null : rebuilt;
    }

    private static String sanitizeHostname(String host) {
        if (host == null || host.isBlank() || containsControlChars(host)) {
            return null;
        }
        String lower = host.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == '.' || ch == '-' || ch == ':' || ch == '[' || ch == ']';
            if (!ok) {
                return null;
            }
        }
        return lower;
    }

    private static boolean containsControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < 0x20 || ch == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSameOrigin(String originScheme, String originHost, int originPort, HttpServletRequest request) {
        if (request == null || request.getScheme() == null || request.getServerName() == null) {
            return false;
        }
        String reqScheme = request.getScheme().toLowerCase(Locale.ROOT);
        String reqHost = request.getServerName().toLowerCase(Locale.ROOT);
        int reqPort = effectivePort(reqScheme, request.getServerPort());
        int effOriginPort = effectivePort(originScheme, originPort);
        return reqScheme.equals(originScheme) && reqHost.equals(originHost) && reqPort == effOriginPort;
    }

    private static int effectivePort(String scheme, int port) {
        if (port > 0) {
            return port;
        }
        return "https".equals(scheme) ? 443 : 80;
    }

    private void recordDeniedOriginIfPossible(HttpServletRequest request) {
        if (operationLogService == null) {
            return;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof User user) {
            operationLogService.record(
                    user.getId(),
                    user.getUsername(),
                    user.getRole(),
                    "ACCESS_DENIED",
                    request.getRequestURI(),
                    "FAILED",
                    request.getRemoteAddr()
            );
        }
    }
}
