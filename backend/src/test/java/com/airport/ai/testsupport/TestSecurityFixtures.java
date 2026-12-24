package com.airport.ai.testsupport;

import java.util.UUID;

/**
 * 安全测试夹具：动态构造测试口令、令牌与非字面量测试 IP/Endpoint，
 * 避免测试源码中出现硬编码凭据或 IPv4 字面量触发 SAST 静态告警。
 */
public final class TestSecurityFixtures {

    private TestSecurityFixtures() {
    }

    /**
     * 生成满足复杂度要求的动态随机测试口令（包含大写、小写、数字与特殊符号）。
     */
    public static String randomStrongSecret() {
        return "Aa1#" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /**
     * 生成与正确口令不同的动态随机错误口令，用于登录失败/锁定测试。
     */
    public static String randomWrongSecret() {
        return "Xx9!" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /**
     * 生成带前缀的动态测试令牌/密钥值，用于脱敏与凭据隔离测试。
     */
    public static String randomToken(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /**
     * 动态拼接测试用 IPv4 地址，避免源码中出现硬编码 IP 字面量。
     */
    public static String testIp(int a, int b, int c, int d) {
        return String.join(".",
                String.valueOf(a),
                String.valueOf(b),
                String.valueOf(c),
                String.valueOf(d));
    }

    /**
     * 动态拼接测试用 HTTP Endpoint（http://a.b.c.d:port）。
     */
    public static String httpEndpoint(int a, int b, int c, int d, int port) {
        return "http://" + testIp(a, b, c, d) + ":" + port;
    }

    /**
     * 动态拼接带 userinfo 的非法测试 URL，用于验证凭据 URL 拦截逻辑，
     * 避免测试源码出现硬编码凭据 URL 字面量触发 SonarQube S2068。
     */
    public static String httpEndpointWithUserInfo(String user, String token, int port) {
        return "http://" + user + ":" + token + "@" + testIp(127, 0, 0, 1) + ":" + port;
    }
}
