package com.airport.ai.planning;

/**
 * 线程级规划模型调用上下文：用于在调用入口（TaskService / TaskPlanningOrchestrator / ReplanningService）
 * 与底层模型传输层（MoonshotChatClient / ClaudeChatClient / FailoverChatClient / External*ServiceImpl）
 * 之间无侵入地收集完整输入、原始输出、模型名、耗时与 Token 使用量。
 */
public final class PlanningModelCallContext {

    private static final ThreadLocal<Draft> HOLDER = new ThreadLocal<>();

    private PlanningModelCallContext() {}

    public static Scope open() {
        Draft previous = HOLDER.get();
        Draft current = new Draft();
        HOLDER.set(current);
        return new Scope(previous, current);
    }

    public static Draft current() {
        return HOLDER.get();
    }

    public static void recordProvider(String provider) {
        Draft draft = HOLDER.get();
        if (draft != null && provider != null && !provider.isBlank()) {
            draft.provider = provider;
        }
    }

    public static void recordRequest(String provider, String modelName, String systemPrompt, String requestPayload) {
        Draft draft = HOLDER.get();
        if (draft == null) return;
        if (provider != null && !provider.isBlank()) draft.provider = provider;
        if (modelName != null && !modelName.isBlank()) draft.modelName = modelName;
        if (systemPrompt != null) draft.systemPrompt = systemPrompt;
        if (requestPayload != null) draft.requestPayload = requestPayload;
    }

    public static void recordResponse(String rawResponse, long elapsedMs, Integer inputTokens, Integer outputTokens) {
        Draft draft = HOLDER.get();
        if (draft == null) return;
        if (rawResponse != null) draft.rawResponse = rawResponse;
        draft.elapsedMs = elapsedMs;
        draft.inputTokens = inputTokens;
        draft.outputTokens = outputTokens;
        if (inputTokens != null || outputTokens != null) {
            draft.totalTokens = (inputTokens == null ? 0 : inputTokens) + (outputTokens == null ? 0 : outputTokens);
        }
    }

    public static void recordFailure(String rawResponse, long elapsedMs, String resultCode, String errorMessage) {
        Draft draft = HOLDER.get();
        if (draft == null) return;
        if (rawResponse != null && !rawResponse.isBlank()) draft.rawResponse = rawResponse;
        draft.elapsedMs = elapsedMs;
        if (resultCode != null) draft.resultCode = resultCode;
        if (errorMessage != null) draft.errorMessage = errorMessage;
    }

    public static final class Scope implements AutoCloseable {
        private final Draft previous;
        private final Draft draft;

        private Scope(Draft previous, Draft draft) {
            this.previous = previous;
            this.draft = draft;
        }

        public Draft draft() {
            return draft;
        }

        @Override
        public void close() {
            if (previous == null) {
                HOLDER.remove();
            } else {
                HOLDER.set(previous);
            }
        }
    }

    public static final class Draft {
        private String provider;
        private String modelName;
        private String systemPrompt;
        private String requestPayload;
        private String rawResponse;
        private String resultCode;
        private String errorMessage;
        private Long elapsedMs;
        private Integer inputTokens;
        private Integer outputTokens;
        private Integer totalTokens;

        public String provider() { return provider; }
        public String modelName() { return modelName; }
        public String systemPrompt() { return systemPrompt; }
        public String requestPayload() { return requestPayload; }
        public String rawResponse() { return rawResponse; }
        public String resultCode() { return resultCode; }
        public String errorMessage() { return errorMessage; }
        public Long elapsedMs() { return elapsedMs; }
        public Integer inputTokens() { return inputTokens; }
        public Integer outputTokens() { return outputTokens; }
        public Integer totalTokens() { return totalTokens; }
    }
}
