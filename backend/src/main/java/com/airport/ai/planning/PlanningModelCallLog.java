package com.airport.ai.planning;

import java.time.LocalDateTime;

/**
 * 规划模型服务调用完整审计记录实体，对应表 {@code planning_model_call_logs}。
 * 记录目标理解、候选计划生成、局部重规划每次调用的完整脱敏输入、原始输出、规划理由、模型名、耗时、Token 及状态。
 */
public class PlanningModelCallLog {

    public static final String CALL_TYPE_GOAL_UNDERSTANDING = "GOAL_UNDERSTANDING";
    public static final String CALL_TYPE_PLAN_GENERATION = "PLAN_GENERATION";
    public static final String CALL_TYPE_REPLANNING = "REPLANNING";

    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";

    private Long id;
    private String requestId;
    private Long taskId;
    private String taskCode;
    private Long taskEventId;
    private String callType;
    private String provider;
    private String modelName;
    private String systemPrompt;
    private String requestPayload;
    private String rawResponse;
    private String parsedResponse;
    private String planRationale;
    private String status;
    private String resultCode;
    private String errorMessage;
    private Long elapsedMs;
    private Integer inputTokens;
    private Integer outputTokens;
    private Integer totalTokens;
    private LocalDateTime createdAt = LocalDateTime.now();

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }
    public String getTaskCode() { return taskCode; }
    public void setTaskCode(String taskCode) { this.taskCode = taskCode; }
    public Long getTaskEventId() { return taskEventId; }
    public void setTaskEventId(Long taskEventId) { this.taskEventId = taskEventId; }
    public String getCallType() { return callType; }
    public void setCallType(String callType) { this.callType = callType; }
    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public String getSystemPrompt() { return systemPrompt; }
    public void setSystemPrompt(String systemPrompt) { this.systemPrompt = systemPrompt; }
    public String getRequestPayload() { return requestPayload; }
    public void setRequestPayload(String requestPayload) { this.requestPayload = requestPayload; }
    public String getRawResponse() { return rawResponse; }
    public void setRawResponse(String rawResponse) { this.rawResponse = rawResponse; }
    public String getParsedResponse() { return parsedResponse; }
    public void setParsedResponse(String parsedResponse) { this.parsedResponse = parsedResponse; }
    public String getPlanRationale() { return planRationale; }
    public void setPlanRationale(String planRationale) { this.planRationale = planRationale; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getResultCode() { return resultCode; }
    public void setResultCode(String resultCode) { this.resultCode = resultCode; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public Long getElapsedMs() { return elapsedMs; }
    public void setElapsedMs(Long elapsedMs) { this.elapsedMs = elapsedMs; }
    public Integer getInputTokens() { return inputTokens; }
    public void setInputTokens(Integer inputTokens) { this.inputTokens = inputTokens; }
    public Integer getOutputTokens() { return outputTokens; }
    public void setOutputTokens(Integer outputTokens) { this.outputTokens = outputTokens; }
    public Integer getTotalTokens() { return totalTokens; }
    public void setTotalTokens(Integer totalTokens) { this.totalTokens = totalTokens; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
