package com.airport.ai.config;

import com.airport.ai.common.ApiResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * 过滤器与安全处理器统一 JSON 错误响应输出工具。
 * 对请求路径与方法做白名单/安全净化，添加 X-Content-Type-Options: nosniff，
 * 并通过字节流直接序列化 JSON，阻断反射型 XSS（CWE-79）。
 */
final class HttpSecurityResponseWriter {

    private static final int MAX_PATH_LENGTH = 256;
    private static final Map<String, String> SAFE_HTTP_METHODS = Map.of(
            "GET", "GET",
            "POST", "POST",
            "PUT", "PUT",
            "PATCH", "PATCH",
            "DELETE", "DELETE",
            "OPTIONS", "OPTIONS",
            "HEAD", "HEAD"
    );

    private HttpSecurityResponseWriter() {
    }

    static void writeErrorJson(ObjectMapper objectMapper,
                               HttpServletRequest request,
                               HttpServletResponse response,
                               int httpStatus,
                               int code,
                               String message) throws IOException {
        ApiResponse<Void> body = ApiResponse.error(code, message);
        body.setPath(sanitizePath(request != null ? request.getRequestURI() : null));
        body.setMethod(sanitizeMethod(request != null ? request.getMethod() : null));

        response.setStatus(httpStatus);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8");
        response.setHeader("X-Content-Type-Options", "nosniff");
        objectMapper.writeValue(response.getOutputStream(), body);
    }

    static String sanitizeMethod(String rawMethod) {
        if (rawMethod == null || rawMethod.isBlank()) {
            return "UNKNOWN";
        }
        return SAFE_HTTP_METHODS.getOrDefault(rawMethod.trim().toUpperCase(Locale.ROOT), "UNKNOWN");
    }

    static String sanitizePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(rawPath.length(), MAX_PATH_LENGTH));
        for (int i = 0; i < rawPath.length() && sb.length() < MAX_PATH_LENGTH; i++) {
            char ch = rawPath.charAt(i);
            if (ch < 0x20 || ch == 0x7F || ch == '<' || ch == '>' || ch == '"' || ch == '\'' || ch == '&') {
                continue;
            }
            sb.append(ch);
        }
        return sb.toString();
    }
}
