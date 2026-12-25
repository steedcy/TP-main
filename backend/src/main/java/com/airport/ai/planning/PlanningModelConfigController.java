package com.airport.ai.planning;

import com.airport.ai.auth.CurrentUser;
import com.airport.ai.common.ApiResponse;
import com.airport.ai.common.PageResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 规划模型配置与调用明细接口（对应 SRS V2.0.1 5.1.4）：
 * SYSTEM_ADMIN 可查看与修改配置；CONFIG_ADMIN 与 OPERATOR 仅可查看配置与查询调用明细。
 */
@RestController
@RequestMapping("/api/v1/system-settings/planning-models")
public class PlanningModelConfigController {
    private final PlanningModelConfigService service;
    private final CurrentUser currentUser;
    @Autowired(required = false)
    private PlanningModelCallLogService callLogService;

    public PlanningModelConfigController(PlanningModelConfigService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('CONFIG_ADMIN', 'SYSTEM_ADMIN', 'OPERATOR')")
    public ApiResponse<Map<String, Object>> get() {
        return ApiResponse.ok(service.currentView());
    }

    @PutMapping
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public ApiResponse<Map<String, Object>> update(@RequestBody PlanningModelConfigService.UpdateRequest request) {
        return ApiResponse.ok(service.update(request, currentUser.get()));
    }

    @GetMapping("/call-logs")
    @PreAuthorize("hasAnyRole('CONFIG_ADMIN', 'SYSTEM_ADMIN', 'OPERATOR')")
    public ApiResponse<PageResult<PlanningModelCallLog>> listCallLogs(
            @RequestParam(required = false) String taskCode,
            @RequestParam(required = false) String callType,
            @RequestParam(required = false) String provider,
            @RequestParam(required = false) String modelName,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startTime,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endTime,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (callLogService == null) {
            return ApiResponse.ok(new PageResult<>(List.of(), 0, page, size));
        }
        return ApiResponse.ok(callLogService.search(taskCode, callType, provider, modelName, status, startTime, endTime, page, size));
    }
}
