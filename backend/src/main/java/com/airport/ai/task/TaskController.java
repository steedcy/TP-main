package com.airport.ai.task;

import com.airport.ai.auth.CurrentUser;
import com.airport.ai.common.ApiResponse;
import com.airport.ai.common.PageResult;
import com.airport.ai.event.TaskEvent;
import com.airport.ai.event.TaskEventService;
import com.airport.ai.task.dto.CancelTaskRequest;
import com.airport.ai.task.dto.ClarifyTaskRequest;
import com.airport.ai.task.dto.ManualActionRequest;
import com.airport.ai.task.dto.PlanVersionView;
import com.airport.ai.task.dto.SubmitTaskRequest;
import com.airport.ai.task.dto.TaskView;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 对应5.4.1开放式任务目标提交与理解、附录B 6.7节任务规划与执行模块。
 * 正式任务的写操作仅运行操作员可发起；系统管理员可查看历史追溯。
 */
@RestController
@RequestMapping("/api/v1/tasks")
@PreAuthorize("hasAnyRole('OPERATOR', 'SYSTEM_ADMIN')")
public class TaskController {

    private final TaskService taskService;
    private final TaskEventService taskEventService;
    private final CurrentUser currentUser;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.airport.ai.planning.PlanningModelCallLogService planningModelCallLogService;

    public TaskController(TaskService taskService, TaskEventService taskEventService, CurrentUser currentUser) {
        this.taskService = taskService;
        this.taskEventService = taskEventService;
        this.currentUser = currentUser;
    }

    @PostMapping
    @PreAuthorize("hasRole('OPERATOR')")
    public ApiResponse<TaskView> submit(@Valid @RequestBody SubmitTaskRequest request) {
        return ApiResponse.ok(TaskView.from(taskService.submit(request, currentUser.get())));
    }

    /**
     * SRS_F024.R01 / NT-S3-004: 模拟行李测量事件自动触发入口。
     * 支持超规触发与非超规直接完成闭环两类分支。
     */
    @PostMapping("/measurement-event")
    @PreAuthorize("hasAnyRole('OPERATOR', 'SYSTEM_ADMIN', 'CONFIG_ADMIN')")
    public ApiResponse<TaskView> measurementEvent(@Valid @RequestBody com.airport.ai.task.dto.BaggageMeasurementEventRequest request) {
        return ApiResponse.ok(TaskView.from(taskService.submitMeasurementEvent(request, currentUser.get())));
    }

    @PostMapping("/baggage-measurement-event")
    @PreAuthorize("hasAnyRole('OPERATOR', 'SYSTEM_ADMIN', 'CONFIG_ADMIN')")
    public ApiResponse<TaskView> baggageMeasurementEvent(@Valid @RequestBody com.airport.ai.task.dto.BaggageMeasurementEventRequest request) {
        return ApiResponse.ok(TaskView.from(taskService.submitMeasurementEvent(request, currentUser.get())));
    }

    /**
     * SRS_F026.R01 / TC-080.S1: 仿真体航班变动事件双触发入口之一。
     */
    @PostMapping("/flight-change-event")
    @PreAuthorize("hasAnyRole('OPERATOR', 'SYSTEM_ADMIN', 'CONFIG_ADMIN')")
    public ApiResponse<TaskView> flightChangeEvent(@Valid @RequestBody com.airport.ai.task.dto.FlightChangeEventRequest request) {
        return ApiResponse.ok(TaskView.from(taskService.submitFlightChangeEvent(request, currentUser.get())));
    }

    @GetMapping
    public ApiResponse<PageResult<TaskView>> list(@RequestParam(required = false) String taskCode,
                                                    @RequestParam(required = false) TaskStatus status,
                                                    @RequestParam(required = false) String taskFamily,
                                                    @RequestParam(required = false) String goalKeyword,
                                                    @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.LocalDateTime createdFrom,
                                                    @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.LocalDateTime createdTo,
                                                    @RequestParam(defaultValue = "1") int page,
                                                    @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(taskService.list(taskCode, status, taskFamily, goalKeyword, createdFrom, createdTo, page, size).map(TaskView::from));
    }

    @GetMapping("/{taskId}")
    public ApiResponse<TaskView> get(@PathVariable Long taskId) {
        return ApiResponse.ok(TaskView.from(taskService.get(taskId)));
    }

    @PostMapping("/{taskId}/clarify")
    @PreAuthorize("hasRole('OPERATOR')")
    public ApiResponse<TaskView> clarify(@PathVariable Long taskId, @Valid @RequestBody ClarifyTaskRequest request) {
        return ApiResponse.ok(TaskView.from(taskService.clarify(taskId, request, currentUser.get())));
    }

    @PostMapping("/{taskId}/cancel")
    @PreAuthorize("hasRole('OPERATOR')")
    public ApiResponse<TaskView> cancel(@PathVariable Long taskId, @Valid @RequestBody CancelTaskRequest request) {
        return ApiResponse.ok(TaskView.from(taskService.cancel(taskId, request.getReason(), currentUser.get())));
    }

    /** 对应5.5.6人工终止，与cancel区分：cancel仅限计划生成前，terminate覆盖6种运行期可终止状态 */
    @PostMapping("/{taskId}/terminate")
    @PreAuthorize("hasRole('OPERATOR')")
    public ApiResponse<TaskView> terminate(@PathVariable Long taskId,
                                            @Valid @RequestBody com.airport.ai.task.dto.TerminateTaskRequest request) {
        if (!Boolean.TRUE.equals(request.getConfirmed())) {
            throw new com.airport.ai.common.BusinessException(com.airport.ai.common.ErrorCode.TERMINATE_REASON_REQUIRED, "请完成二次确认");
        }
        String cleanReason = request.getReason() == null ? "" : request.getReason().trim();
        if (cleanReason.isEmpty()) {
            throw new com.airport.ai.common.BusinessException(com.airport.ai.common.ErrorCode.TERMINATE_REASON_REQUIRED, "请填写终止原因");
        }
        if (cleanReason.length() > 200) {
            throw new com.airport.ai.common.BusinessException(com.airport.ai.common.ErrorCode.PARAM_FORMAT_ERROR, "终止原因最长200位");
        }
        return ApiResponse.ok(TaskView.from(taskService.terminate(taskId, cleanReason, currentUser.get())));
    }

    @GetMapping("/{taskId}/events")
    public ApiResponse<List<TaskEvent>> events(@PathVariable Long taskId) {
        return ApiResponse.ok(taskEventService.listByTask(taskId));
    }

    /**
     * 按事件ID只读查询单条任务过程追溯事件（SRS_NF016.R01）：事件仅可追加，不开放任何PUT/DELETE/PATCH方法，
     * 使得针对 /api/v1/tasks/{taskId}/events/{eventId} 的修改或删除请求统一返回 405 Method Not Allowed。
     */
    @GetMapping("/{taskId}/events/{eventId}")
    public ApiResponse<TaskEvent> getEvent(@PathVariable Long taskId, @PathVariable Long eventId) {
        return taskEventService.listByTask(taskId).stream()
                .filter(e -> eventId.equals(e.getId()))
                .findFirst()
                .map(ApiResponse::ok)
                .orElseThrow(() -> new com.airport.ai.common.BusinessException(
                        com.airport.ai.common.ErrorCode.RESOURCE_NOT_FOUND, "任务事件不存在"));
    }

    @PostMapping("/{taskId}/manual-actions")
    @PreAuthorize("hasRole('OPERATOR')")
    public ApiResponse<TaskView> manualAction(@PathVariable Long taskId, @Valid @RequestBody ManualActionRequest request) {
        return ApiResponse.ok(TaskView.from(taskService.manualAction(taskId, request.getAction(), request.getReason(), request.getTaskGoal(), currentUser.get())));
    }

    @GetMapping("/{taskId}/plan-versions")
    public ApiResponse<List<PlanVersionView>> planVersions(@PathVariable Long taskId) {
        return ApiResponse.ok(taskService.listPlanVersions(taskId).stream().map(PlanVersionView::from).toList());
    }

    @GetMapping("/{taskId}/context-snapshots")
    public ApiResponse<List<ContextSnapshot>> contextSnapshots(@PathVariable Long taskId) {
        return ApiResponse.ok(taskService.listContextSnapshots(taskId));
    }

    /** 对应5.5.1/5.5.2界面元素：步骤设备分配、指令与执行反馈情况 */
    @GetMapping("/{taskId}/step-assignments")
    public ApiResponse<List<com.airport.ai.task.dto.TaskStepAssignmentView>> stepAssignments(@PathVariable Long taskId) {
        return ApiResponse.ok(taskService.listStepAssignments(taskId));
    }

    /** 查询该任务全过程中的规划模型调用明细（目标理解、计划生成、局部重规划） */
    @GetMapping("/{taskId}/model-calls")
    public ApiResponse<List<com.airport.ai.planning.PlanningModelCallLog>> modelCalls(@PathVariable Long taskId) {
        return ApiResponse.ok(planningModelCallLogService == null ? List.of() : planningModelCallLogService.listByTask(taskId));
    }
}
