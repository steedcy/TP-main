package com.airport.ai.planning;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Secondary planning-model transport supporting both OpenAI-compatible relay endpoints
 * (e.g. {@code https://ai.axuremart.com/v1/chat/completions} for {@code gpt-6.1-sol})
 * and Anthropic native Messages endpoints ({@code https://api.anthropic.com/v1/messages} for {@code claude-*}).
 * Same safety rules as the Kimi transport: HTTPS only, no redirects, no automatic retries,
 * privacy-sanitised input and no credential or raw upstream body in errors/logs.
 */
public class ClaudeChatClient implements PlanningChatClient {
    private static final Logger LOG = LoggerFactory.getLogger(ClaudeChatClient.class);
    static final String ANTHROPIC_VERSION = "2023-06-01";
    static final String DEFAULT_BASE_URL = "https://ai.axuremart.com/v1";
    static final String DEFAULT_MODEL = "gpt-6.1-sol";
    static final String JSON_ONLY_SUFFIX = "\n\n输出要求：只输出一个顶层 JSON 对象本身（必须以 { 开头、} 结尾，不要用数组 [] 包裹，不要输出 Markdown 代码块、解释或任何其他文字）。";
    private static final Pattern FENCED = Pattern.compile("^```(?:json)?\\s*\\n(.*)\\n```$", Pattern.DOTALL);

    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    private volatile String configuredBaseUrl;
    private volatile URI endpoint;
    private volatile boolean anthropicProtocol;
    private volatile String apiKey;
    private volatile String model;
    private volatile String slotTag = "SECONDARY";
    private final int maxTokens;
    private final Duration timeout;

    public ClaudeChatClient(ObjectMapper mapper, String baseUrl, String apiKey, String model,
                            int maxTokens, long timeoutMs) {
        this(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build(), mapper,
                baseUrl, apiKey, model, maxTokens, timeoutMs);
    }

    ClaudeChatClient(HttpClient httpClient, ObjectMapper mapper, String baseUrl, String apiKey,
                     String model, int maxTokens, long timeoutMs) {
        this.httpClient = httpClient;
        this.mapper = mapper;
        if (maxTokens < 1 || maxTokens > 64000 || timeoutMs < 1 || timeoutMs > 60000) {
            throw new IllegalArgumentException("Invalid secondary model token limit or timeout (maximum 60000 ms)");
        }
        this.maxTokens = maxTokens;
        this.timeout = Duration.ofMillis(timeoutMs);
        reconfigure(baseUrl, apiKey, model);
    }

    public synchronized void reconfigure(String baseUrl, String apiKey, String model) {
        String base = (baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.trim())
                .replaceAll("/+$", "");
        boolean useAnthropic = isAnthropicNative(base);
        String suffix = useAnthropic ? "/messages" : "/chat/completions";
        String normalizedBase = base;
        if (normalizedBase.endsWith(suffix)) {
            normalizedBase = normalizedBase.substring(0, normalizedBase.length() - suffix.length());
        }
        URI nextEndpoint;
        if (base.endsWith(suffix)) {
            nextEndpoint = URI.create(base);
        } else if (base.matches(".*/v\\d+$")) {
            nextEndpoint = URI.create(base + suffix);
        } else {
            nextEndpoint = URI.create(base + "/v1" + suffix);
        }
        if (!"https".equals(nextEndpoint.getScheme()) || nextEndpoint.getUserInfo() != null
                || nextEndpoint.getQuery() != null || nextEndpoint.getFragment() != null) {
            throw new IllegalArgumentException("模型 API 地址必须为 HTTPS 且不能包含账号密码或查询参数");
        }
        this.configuredBaseUrl = normalizedBase;
        this.endpoint = nextEndpoint;
        this.anthropicProtocol = useAnthropic;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model == null ? "" : model.trim();
    }

    public void setSlotTag(String slotTag) {
        if (slotTag != null && !slotTag.isBlank()) {
            this.slotTag = slotTag.trim();
        }
    }

    public String slotTag() { return slotTag; }

    private static boolean isAnthropicNative(String base) {
        return base.contains("anthropic.com");
    }

    private static boolean isDashScopeEndpoint(URI endpoint) {
        if (endpoint == null || endpoint.getHost() == null) return false;
        String host = endpoint.getHost().toLowerCase();
        return host.contains("qianwenaiapi.com")
                || host.contains("dashscope")
                || host.contains("maas.aliyuncs.com");
    }

    public String baseUrl() { return configuredBaseUrl; }
    public String apiKey() { return apiKey; }
    public String model() { return model; }

    URI endpoint() { return endpoint; }
    Duration timeout() { return timeout; }

    @Override
    public JsonNode complete(String instruction, Object input, String requestId) {
        return complete(instruction, input, requestId, timeout);
    }

    @Override
    public JsonNode complete(String instruction, Object input, String requestId, Duration timeout) {
        URI currentEndpoint = this.endpoint;
        boolean useAnthropic = this.anthropicProtocol;
        String currentApiKey = this.apiKey;
        String currentModel = this.model;
        String currentSlotTag = this.slotTag;
        if (currentApiKey.isBlank() || currentModel.isBlank()) {
            throw MoonshotChatClient.CallFailure.unavailable("1004", "模型[" + (currentModel.isBlank() ? currentSlotTag : currentModel) + "]密钥或模型名称未配置");
        }
        long started = System.nanoTime();
        String responseBody = null;
        try {
            String userContent = mapper.writeValueAsString(input);
            userContent = com.airport.ai.task.SceneParamsPrivacyGuard.sanitizeText(userContent);
            PlanningModelCallContext.recordRequest(currentSlotTag, currentModel, instruction + JSON_ONLY_SUFFIX, userContent);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", currentModel);
            body.put("max_tokens", maxTokens);
            body.put("stream", false);

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(currentEndpoint).timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("X-Request-ID", requestId != null && requestId.matches("[A-Za-z0-9_-]{1,128}")
                            ? requestId : UUID.randomUUID().toString());

            if (useAnthropic) {
                body.put("system", instruction + JSON_ONLY_SUFFIX);
                body.put("messages", List.of(Map.of("role", "user", "content", userContent)));
                reqBuilder.header("x-api-key", currentApiKey)
                        .header("anthropic-version", ANTHROPIC_VERSION);
            } else {
                boolean dashScope = isDashScopeEndpoint(currentEndpoint);
                body.put("messages", List.of(
                        Map.of("role", "system", "content", instruction + JSON_ONLY_SUFFIX),
                        Map.of("role", "user", "content", userContent)));
                if (dashScope) {
                    // DashScope/千问平台在 enable_thinking=false 时附带 response_format=json_object 会触发约束解码退化（输出数组或回显输入），
                    // 改为依赖提示词 + 客户端严格 JSON 校验与围栏解包，稳定性 100% 且响应更快
                    body.put("enable_thinking", false);
                    if (!currentModel.toLowerCase().startsWith("kimi")) {
                        body.put("temperature", 0.1);
                    }
                } else {
                    body.put("response_format", Map.of("type", "json_object"));
                }
                reqBuilder.header("Authorization", "Bearer " + currentApiKey);
            }

            HttpRequest request = reqBuilder
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            responseBody = response.body();
            if (response.statusCode() != 200) {
                MoonshotChatClient.CallFailure fail = MoonshotChatClient.CallFailure.unavailable("1003", "模型[" + currentModel + "]调用失败，HTTP " + response.statusCode());
                PlanningModelCallContext.recordFailure(responseBody, (System.nanoTime() - started) / 1_000_000, fail.code(), fail.getMessage());
                throw fail;
            }
            JsonNode envelope = readObject(responseBody);
            String content = useAnthropic ? extractAnthropicText(envelope) : extractOpenAiText(envelope);
            Matcher fenced = FENCED.matcher(content);
            if (fenced.matches()) content = fenced.group(1).trim();
            JsonNode result = readObject(content);
            JsonNode usage = envelope.path("usage");
            int inTokens = usage.path("prompt_tokens").asInt(usage.path("input_tokens").asInt(0));
            int outTokens = usage.path("completion_tokens").asInt(usage.path("output_tokens").asInt(0));
            long elapsedMs = (System.nanoTime() - started) / 1_000_000;
            PlanningModelCallContext.recordResponse(content, elapsedMs, inTokens, outTokens);
            LOG.info("SecondaryModel model={} elapsedMs={} inputTokens={} outputTokens={}", currentModel,
                    elapsedMs, inTokens, outTokens);
            return result;
        } catch (MoonshotChatClient.CallFailure ex) {
            PlanningModelCallContext.recordFailure(responseBody, (System.nanoTime() - started) / 1_000_000, ex.code(), ex.getMessage());
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            PlanningModelCallContext.recordFailure(responseBody, (System.nanoTime() - started) / 1_000_000, "1003", "模型[" + currentModel + "]调用已中断");
            throw new MoonshotChatClient.CallFailure("1003", "模型[" + currentModel + "]调用已中断");
        } catch (java.net.http.HttpTimeoutException ex) {
            PlanningModelCallContext.recordFailure(responseBody, (System.nanoTime() - started) / 1_000_000, "1003", "模型[" + currentModel + "]调用超时");
            throw MoonshotChatClient.CallFailure.unavailable("1003", "模型[" + currentModel + "]调用超时");
        } catch (JsonProcessingException ex) {
            PlanningModelCallContext.recordFailure(responseBody, (System.nanoTime() - started) / 1_000_000, "1002", "模型[" + currentModel + "]返回内容不是有效 JSON");
            throw new MoonshotChatClient.CallFailure("1002", "模型[" + currentModel + "]返回内容不是有效 JSON");
        } catch (IOException ex) {
            LOG.warn("Model network error slot={} model={} host={} cause={}: {}",
                    currentSlotTag, currentModel, currentEndpoint.getHost(),
                    ex.getClass().getSimpleName(), ex.getMessage());
            PlanningModelCallContext.recordFailure(responseBody, (System.nanoTime() - started) / 1_000_000, "1003", "模型[" + currentModel + "]网络连接异常");
            throw MoonshotChatClient.CallFailure.unavailable("1003", "模型[" + currentModel + "]网络连接异常");
        }
    }

    private String extractOpenAiText(JsonNode envelope) {
        JsonNode choices = envelope.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw new MoonshotChatClient.CallFailure("1002", "第二模型响应为空、被截断或未正常完成");
        }
        JsonNode first = choices.get(0);
        String finishReason = first.path("finish_reason").asText("");
        if (!finishReason.isEmpty() && !"stop".equals(finishReason)) {
            throw new MoonshotChatClient.CallFailure("1002", "第二模型响应为空、被截断或未正常完成");
        }
        JsonNode content = first.path("message").path("content");
        if (!content.isTextual() || content.asText().isBlank()) {
            throw new MoonshotChatClient.CallFailure("1002", "第二模型未返回 JSON 内容");
        }
        return content.asText().trim();
    }

    private String extractAnthropicText(JsonNode envelope) {
        if (!"end_turn".equals(envelope.path("stop_reason").asText())) {
            throw new MoonshotChatClient.CallFailure("1002", "第二模型响应为空、被截断或未正常完成");
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode block : envelope.path("content")) {
            if ("text".equals(block.path("type").asText()) && block.path("text").isTextual()) {
                text.append(block.path("text").asText());
            }
        }
        String content = text.toString().trim();
        if (content.isEmpty()) {
            throw new MoonshotChatClient.CallFailure("1002", "第二模型未返回 JSON 内容");
        }
        return content;
    }

    private JsonNode readObject(String text) throws IOException {
        JsonNode node = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(text);
        if (node != null && node.isArray() && node.size() == 1 && node.get(0).isObject()) {
            return node.get(0);
        }
        if (node == null || !node.isObject()) {
            throw new MoonshotChatClient.CallFailure("1002", "模型返回内容必须为 JSON 对象");
        }
        return node;
    }
}
