package com.airport.ai.planning;

import com.airport.ai.common.PageResult;
import com.airport.ai.task.SceneParamsPrivacyGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 规划模型调用审计记录服务：负责脱敏落库、关联时间线事件、按任务查询及后台分页筛选查询。
 * 写入采用独立事务（REQUIRES_NEW）并捕获异常，确保即使外层任务事务回滚也能保留完整调用证据，
 * 且日志写入异常绝不阻断正常业务规划链路。
 */
@Service
public class PlanningModelCallLogService {

    private static final Logger LOG = LoggerFactory.getLogger(PlanningModelCallLogService.class);

    private final PlanningModelCallLogMapper mapper;
    private final ObjectMapper objectMapper;

    public PlanningModelCallLogService(PlanningModelCallLogMapper mapper, ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long recordGoalUnderstanding(Long taskId, String taskCode, GoalUnderstandingRequest request,
                                        GoalUnderstandingResponse response, Throwable failure,
                                        PlanningModelCallContext.Draft draft, long fallbackElapsedMs) {
        try {
            PlanningModelCallLog log = buildBaseLog(taskId, taskCode,
                    PlanningModelCallLog.CALL_TYPE_GOAL_UNDERSTANDING,
                    request == null ? null : request.getRequestId(),
                    request, draft, fallbackElapsedMs);
            if (response != null) {
                log.setParsedResponse(safeJson(response));
                log.setResultCode(response.getResultCode());
                if (response.isSuccess()) {
                    log.setStatus(PlanningModelCallLog.STATUS_SUCCESS);
                } else {
                    log.setStatus(PlanningModelCallLog.STATUS_FAILED);
                    log.setErrorMessage(sanitize(firstNonBlank(response.getErrorMessage(), draft == null ? null : draft.errorMessage())));
                }
            } else {
                log.setStatus(PlanningModelCallLog.STATUS_FAILED);
                log.setResultCode(firstNonBlank(draft == null ? null : draft.resultCode(), "1003"));
                String err = failure != null ? failure.getMessage() : "目标理解服务返回空响应";
                log.setErrorMessage(sanitize(firstNonBlank(err, draft == null ? null : draft.errorMessage())));
            }
            mapper.insert(log);
            return log.getId();
        } catch (Exception ex) {
            LOG.warn("Failed to persist goal understanding model call log for task {}: {}", taskId, ex.getMessage());
            return null;
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long recordPlanning(Long taskId, String taskCode, String callType, PlanningRequest request,
                               PlanningResponse response, Throwable failure,
                               PlanningModelCallContext.Draft draft, long fallbackElapsedMs) {
        try {
            PlanningModelCallLog log = buildBaseLog(taskId, taskCode,
                    callType,
                    request == null ? null : request.getRequestId(),
                    request, draft, fallbackElapsedMs);
            if (response != null) {
                log.setParsedResponse(safeJson(response));
                log.setPlanRationale(sanitize(response.getPlanRationale()));
                log.setResultCode(response.getResultCode());
                if (response.isSuccess()) {
                    log.setStatus(PlanningModelCallLog.STATUS_SUCCESS);
                } else {
                    log.setStatus(PlanningModelCallLog.STATUS_FAILED);
                    log.setErrorMessage(sanitize(firstNonBlank(response.getErrorMessage(), draft == null ? null : draft.errorMessage())));
                }
            } else {
                log.setStatus(PlanningModelCallLog.STATUS_FAILED);
                log.setResultCode(firstNonBlank(draft == null ? null : draft.resultCode(), "1003"));
                String err = failure != null ? failure.getMessage() : "规划模型服务返回空响应";
                log.setErrorMessage(sanitize(firstNonBlank(err, draft == null ? null : draft.errorMessage())));
            }
            mapper.insert(log);
            return log.getId();
        } catch (Exception ex) {
            LOG.warn("Failed to persist planning model call log for task {}: {}", taskId, ex.getMessage());
            return null;
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void bindTaskEvent(Long logId, Long taskEventId) {
        if (logId == null || taskEventId == null) return;
        try {
            mapper.updateTaskEventId(logId, taskEventId);
        } catch (Exception ex) {
            LOG.warn("Failed to bind model call log {} to task event {}: {}", logId, taskEventId, ex.getMessage());
        }
    }

    public List<PlanningModelCallLog> listByTask(Long taskId) {
        if (taskId == null) return List.of();
        return mapper.findByTaskId(taskId);
    }

    public PageResult<PlanningModelCallLog> search(String taskCode, String callType, String provider,
                                                   String modelName, String status,
                                                   LocalDateTime startTime, LocalDateTime endTime,
                                                   int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        PageHelper.startPage(safePage, safeSize);
        List<PlanningModelCallLog> list = mapper.searchPaged(
                trimOrNull(taskCode), trimOrNull(callType), trimOrNull(provider),
                trimOrNull(modelName), trimOrNull(status), startTime, endTime);
        return PageResult.of(new PageInfo<>(list));
    }

    private PlanningModelCallLog buildBaseLog(Long taskId, String taskCode, String callType, String requestId,
                                              Object fallbackRequest, PlanningModelCallContext.Draft draft,
                                              long fallbackElapsedMs) {
        PlanningModelCallLog log = new PlanningModelCallLog();
        log.setRequestId(requestId != null && !requestId.isBlank() ? requestId : java.util.UUID.randomUUID().toString());
        log.setTaskId(taskId);
        log.setTaskCode(taskCode);
        log.setCallType(callType);
        log.setCreatedAt(LocalDateTime.now());

        if (draft != null) {
            log.setProvider(firstNonBlank(draft.provider(), "EXTERNAL"));
            log.setModelName(draft.modelName());
            log.setSystemPrompt(draft.systemPrompt());
            log.setRequestPayload(sanitize(draft.requestPayload() != null ? draft.requestPayload() : safeJson(fallbackRequest)));
            log.setRawResponse(sanitize(draft.rawResponse()));
            log.setElapsedMs(draft.elapsedMs() != null ? draft.elapsedMs() : fallbackElapsedMs);
            log.setInputTokens(draft.inputTokens());
            log.setOutputTokens(draft.outputTokens());
            log.setTotalTokens(draft.totalTokens());
        } else {
            log.setProvider("EXTERNAL");
            log.setRequestPayload(sanitize(safeJson(fallbackRequest)));
            log.setElapsedMs(fallbackElapsedMs);
        }
        return log;
    }

    private String safeJson(Object value) {
        if (value == null) return null;
        try {
            return sanitize(objectMapper.writeValueAsString(value));
        } catch (Exception ex) {
            return sanitize(String.valueOf(value));
        }
    }

    private String sanitize(String text) {
        return text == null ? null : SceneParamsPrivacyGuard.sanitizeText(text);
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        if (b != null && !b.isBlank()) return b;
        return null;
    }

    private static String trimOrNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
