package com.airport.ai.device;

import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.device.dto.StatusReportRequest;
import com.airport.ai.common.PageResult;
import com.airport.ai.event.TaskEventService;
import com.airport.ai.task.TaskExceptionService;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 对应5.2.2设备代理生命周期管理、5.2.3设备状态上报与离线判断
 */
@Service
public class DeviceAgentService {

    private final DeviceAgentMapper deviceAgentMapper;
    private final DeviceMapper deviceMapper;
    private final OperationLogService operationLogService;
    private final TaskEventService taskEventService;
    private final DeviceEventService deviceEventService;
    private final TaskExceptionService taskExceptionService;
    @org.springframework.beans.factory.annotation.Autowired private com.airport.ai.task.TaskMapper taskMapper;
    @org.springframework.beans.factory.annotation.Autowired private DeviceCommandMapper commandMapper;

    public DeviceAgentService(DeviceAgentMapper deviceAgentMapper,
                               DeviceMapper deviceMapper,
                               OperationLogService operationLogService,
                               TaskEventService taskEventService,
                               DeviceEventService deviceEventService,
                               TaskExceptionService taskExceptionService) {
        this.deviceAgentMapper = deviceAgentMapper;
        this.deviceMapper = deviceMapper;
        this.operationLogService = operationLogService;
        this.taskEventService = taskEventService;
        this.deviceEventService = deviceEventService;
        this.taskExceptionService = taskExceptionService;
    }

    public PageResult<DeviceAgent> list(String agentStatus, String onlineStatus, int page, int size) {
        PageHelper.startPage(page, size);
        java.util.List<DeviceAgent> result = deviceAgentMapper.searchPaged(
                (agentStatus == null || agentStatus.isBlank()) ? null : agentStatus,
                (onlineStatus == null || onlineStatus.isBlank()) ? null : onlineStatus);
        return PageResult.of(new PageInfo<>(result));
    }

    public DeviceAgent get(Long agentId) {
        return deviceAgentMapper.findById(agentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_AGENT_NOT_FOUND));
    }

    public DeviceAgent getByCode(String agentCode) {
        return deviceAgentMapper.findByAgentCode(agentCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_AGENT_NOT_FOUND));
    }

    @org.springframework.beans.factory.annotation.Autowired private DeviceCapabilityMapper capabilityMapper;

    /** 代理所属设备当前已启用能力的编码+名称摘要 */
    public java.util.List<java.util.Map<String, String>> enabledCapabilitySummary(DeviceAgent agent) {
        return capabilityMapper.findByDeviceIdAndCapabilityStatus(agent.getDeviceId(), "ENABLED").stream()
                .map(c -> java.util.Map.of("capabilityCode", c.getCapabilityCode(), "capabilityName", c.getCapabilityName()))
                .toList();
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DeviceEventMapper eventMapper;

    /** 离线提示：最近一次离线事件的时间/原因码/说明，及是否影响任务（占用任务步骤即影响） */
    public java.util.Map<String, Object> offlineInfo(DeviceAgent agent) {
        if (!"OFFLINE".equals(agent.getOnlineStatus()) || eventMapper == null) return null;
        DeviceEvent event = eventMapper.findLatestOffline(agent.getId());
        java.util.Map<String, Object> info = new java.util.LinkedHashMap<>();
        info.put("agentCode", agent.getAgentCode());
        info.put("offlineAt", event == null ? null : event.getOccurredAt());
        info.put("reasonCode", event == null ? null : event.getReasonCode());
        info.put("detail", event == null ? null : event.getDetailSummary());
        info.put("affectsTask", agent.getCurrentTaskId() != null);
        return info;
    }

    public Device getDeviceOf(DeviceAgent agent) {
        return deviceMapper.findById(agent.getDeviceId())
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_NOT_FOUND));
    }

    public void disableByCode(String agentCode, boolean confirmed, User operator) {
        disable(getByCode(agentCode).getId(), confirmed, operator);
    }

    /**
     * 停用代理需二次确认（对应附录B 6.3.3节confirmed标记）。若存在占用中的任务步骤，
     * 先按5.5.3异常恢复流程处理再释放占用（对应5.2.2业务规则5）——本模块记录待处理事件，
     * 实际候选切换/重新规划判断属于5.5执行监督模块职责，此处仅确保停用前置条件与占用释放动作完整。
     */
    @Transactional
    public void disable(Long agentId, boolean confirmed, User operator) {
        if (!confirmed) {
            throw new BusinessException(ErrorCode.PARAM_MISSING, "请二次确认停用操作");
        }
        DeviceAgent agent = get(agentId);
        if ("ARCHIVED".equals(agent.getAgentStatus())) {
            throw new BusinessException(ErrorCode.DEVICE_AGENT_NOT_FOUND, "代理已归档，不可再次停用");
        }
        // 先置停用/离线使其立即退出候选，再按5.5.3恢复占用步骤，最后释放占用（SRS_F004.R05、DEF-S3-055）
        java.util.Map<String, Object> beforeAgent = new java.util.LinkedHashMap<>();
        beforeAgent.put("agentCode", agent.getAgentCode());
        beforeAgent.put("agentStatus", agent.getAgentStatus());
        beforeAgent.put("onlineStatus", agent.getOnlineStatus());
        beforeAgent.put("workStatus", agent.getWorkStatus());
        beforeAgent.put("currentTaskId", agent.getCurrentTaskId());

        agent.setAgentStatus("DISABLED");
        agent.setOnlineStatus("OFFLINE");
        deviceAgentMapper.update(agent);
        int recovered = taskExceptionService.handleAgentDisabled(agent);
        if (agent.getCurrentTaskId() != null || recovered > 0) {
            Long occupied = agent.getCurrentTaskId();
            agent.setCurrentTaskId(null);
            agent.setCurrentStepSeq(null);
            agent.setWorkStatus("IDLE");
            deviceAgentMapper.update(agent);
            deviceEventService.append(agent.getId(), "AGENT_OCCUPATION_RELEASED", "OPERATOR", null,
                    "代理停用，已按异常恢复流程处理" + recovered + "个进行中步骤并释放占用" + (occupied == null ? "" : "（原任务" + occupied + "）"));
        }
        deviceEventService.append(agent.getId(), "AGENT_DISABLED", "OPERATOR", null,
                "配置管理员" + operator.getUsername() + "停用了设备代理" + agent.getAgentCode());
        java.util.Map<String, Object> afterAgent = new java.util.LinkedHashMap<>();
        afterAgent.put("agentCode", agent.getAgentCode());
        afterAgent.put("agentStatus", agent.getAgentStatus());
        afterAgent.put("onlineStatus", agent.getOnlineStatus());
        afterAgent.put("workStatus", agent.getWorkStatus());
        afterAgent.put("currentTaskId", agent.getCurrentTaskId());
        java.util.Map<String, Object> detail = new java.util.LinkedHashMap<>();
        detail.put("action", "DISABLE");
        detail.put("before", beforeAgent);
        detail.put("after", afterAgent);
        detail.put("recoveredSteps", recovered);
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "DEVICE_AGENT_DISABLE", agent.getAgentCode(), "SUCCESS", null, detail);
    }

    /**
     * 设备/仿真体状态上报入口（对应5.2.3业务规则1）。格式非法时丢弃并记录格式异常事件，
     * 不影响在线判断之外的业务状态（业务规则8）——即上报失败不会把代理错误地标记为在线或离线，
     * 只是简单丢弃本次数据，在线状态仍由心跳超时任务统一判断。
     */
    @Transactional
    public void reportStatus(String deviceCode, StatusReportRequest request) {
        Device device = deviceMapper.findByDeviceCode(deviceCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_NOT_FOUND));
        DeviceAgent agent = deviceAgentMapper.findByDeviceId(device.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_AGENT_NOT_FOUND));

        reportStatus(agent, device, "ONLINE", request.getWorkStatus(), request.getPositionX(), request.getPositionY());
    }

    @Transactional
    public void reportStatus(String agentCode, String onlineStatus, String workStatus,
                             java.math.BigDecimal positionX, java.math.BigDecimal positionY) {
        reportStatus(agentCode, onlineStatus, workStatus, positionX, positionY, null);
    }

    @Transactional
    public void reportStatus(String agentCode, String onlineStatus, String workStatus,
                             java.math.BigDecimal positionX, java.math.BigDecimal positionY, String businessStatus) {
        reportStatus(agentCode, onlineStatus, workStatus, positionX, positionY, businessStatus, null);
    }

    /** 带上报区域：合法（预置）区域同步到设备所属区域，非法区域忽略，不影响本次其余状态的保存 */
    @Transactional
    public void reportStatus(String agentCode, String onlineStatus, String workStatus,
                             java.math.BigDecimal positionX, java.math.BigDecimal positionY, String businessStatus,
                             String zone) {
        DeviceAgent agent = getByCode(agentCode);
        Device device = getDeviceOf(agent);
        reportStatus(agent, device, onlineStatus, workStatus, positionX, positionY, businessStatus);
        syncReportedZone(device, zone);
    }

    @org.springframework.beans.factory.annotation.Value("${app.device.preset-areas:隔离区内,隔离区外}")
    private String presetAreasConfig = "隔离区内,隔离区外";

    private void syncReportedZone(Device device, String zone) {
        String effectiveZone = zone;
        // 若设备当前物理坐标明确位于隔离区内/隔离区外，则以实际物理坐标所属隔离区为准，防止上报区域与坐标冲突
        if (device.getPositionY() != null
                && ("隔离区内".equals(device.getAreaCode()) || "隔离区外".equals(device.getAreaCode())
                || "隔离区内".equals(zone) || "隔离区外".equals(zone))) {
            double y = device.getPositionY().doubleValue();
            if (y >= 0.0 && y < com.airport.ai.task.SpatialRuleConfig.HOLDING_ZONE_MAX_Y) {
                effectiveZone = "隔离区内";
            } else if (y > com.airport.ai.task.SpatialRuleConfig.CHECKIN_HALL_MIN_Y && y <= 600.0) {
                effectiveZone = "隔离区外";
            }
        }
        if (effectiveZone == null || effectiveZone.isBlank() || effectiveZone.equals(device.getAreaCode())) return;
        boolean preset = java.util.Arrays.stream(presetAreasConfig.split(",")).map(String::trim).anyMatch(effectiveZone::equals);
        if (!preset) return;
        device.setAreaCode(effectiveZone);
        deviceMapper.update(device);
    }

    private void reportStatus(DeviceAgent agent, Device device, String onlineStatus, String workStatus,
                              java.math.BigDecimal positionX, java.math.BigDecimal positionY) {
        reportStatus(agent, device, onlineStatus, workStatus, positionX, positionY, null);
    }

    private void reportStatus(DeviceAgent agent, Device device, String onlineStatus, String workStatus,
                              java.math.BigDecimal positionX, java.math.BigDecimal positionY, String businessStatus) {
        if (!"ENABLED".equals(agent.getAgentStatus())) {
            throw new BusinessException(ErrorCode.DEVICE_AGENT_NOT_FOUND, "设备代理未启用");
        }
        if (!"ONLINE".equals(onlineStatus) && !"OFFLINE".equals(onlineStatus)) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "onlineStatus取值非法");
        }
        if (!"IDLE".equals(workStatus) && !"BUSY".equals(workStatus)) {
            // 格式非法：丢弃本次上报，记录格式异常事件，不改变在线状态（对应业务规则8）
            if (agent.getCurrentTaskId() != null) {
                taskEventService.append(agent.getCurrentTaskId(), "STATUS_REPORT_FORMAT_INVALID", "SYSTEM",
                        "ERR_INVALID_FORMAT", "设备" + device.getDeviceCode() + "上报workStatus取值非法: " + workStatus);
            }
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "workStatus取值非法");
        }

        if ("ONLINE".equals(onlineStatus) && "IDLE".equals(workStatus)
                && agent.getCurrentTaskId() != null && taskMapper != null) {
            Long taskId = agent.getCurrentTaskId();
            taskMapper.findById(taskId).ifPresent(task -> {
                if (task.getStatus() == com.airport.ai.task.TaskStatus.COMPLETED
                        || task.getStatus() == com.airport.ai.task.TaskStatus.FAILED) {
                    agent.setCurrentTaskId(null);
                    agent.setCurrentStepSeq(null);
                    taskEventService.append(taskId, "AGENT_STALE_TASK_REFERENCE_CLEARED", "SYSTEM", null,
                            "设备代理" + agent.getAgentCode() + "上报空闲，清理已结束任务的残留占用");
                }
            });
        }
        if ("IDLE".equals(workStatus) && agent.getCurrentTaskId() != null && taskMapper != null
                && taskMapper.findById(agent.getCurrentTaskId())
                        .map(t -> t.getStatus() == com.airport.ai.task.TaskStatus.MANUAL_TERMINATED)
                        .orElse(false)) {
            Long terminatedTaskId = agent.getCurrentTaskId();
            boolean confirmed = false;
            if ("ONLINE".equals(onlineStatus) && commandMapper != null) {
                for (DeviceCommandRecord command : commandMapper.findRecentByAgentCode(agent.getAgentCode(), 20)) {
                    if ("TASK_CANCEL".equals(command.getCommandType())
                            && terminatedTaskId.equals(command.getTaskId())) {
                        if ("CONFIRMED_IDLE".equals(command.getCommandStatus())) {
                            confirmed = true;
                            break;
                        }
                        if ("SENT".equals(command.getCommandStatus()) || "TIMED_OUT".equals(command.getCommandStatus()) || "DELIVERY_FAILED".equals(command.getCommandStatus())) {
                            confirmed = commandMapper.updateStatus(agent.getAgentCode(), command.getCommandId(),
                                    "TASK_CANCEL", command.getAttemptNo(), "CONFIRMED_IDLE", null) == 1;
                            if (confirmed) break;
                        }
                    }
                }
            }
            if (confirmed) {
                agent.setCurrentTaskId(null);
                agent.setCurrentStepSeq(null);
                taskEventService.append(terminatedTaskId, "TASK_CANCEL_CONFIRMED_IDLE", "SYSTEM", null,
                        "设备代理" + agent.getAgentCode() + "上报空闲，解除人工终止任务的设备占用");
            } else {
                // An offline or uncorrelated idle report cannot prove that cancellation was delivered.
                workStatus = "BUSY";
            }
        }
        boolean wasOffline = "OFFLINE".equals(agent.getOnlineStatus());
        agent.setOnlineStatus(onlineStatus);
        agent.setWorkStatus(workStatus);
        if (businessStatus != null) agent.setBusinessStatus(businessStatus);
        agent.setLastReportedAt(LocalDateTime.now());
        deviceAgentMapper.update(agent);

        if (positionX != null && positionY != null) {
            device.setPositionX(positionX);
            device.setPositionY(positionY);
            deviceMapper.update(device);
        }

        if ("OFFLINE".equals(onlineStatus) && !wasOffline) {
            deviceEventService.append(agent.getId(), "AGENT_OFFLINE_REPORTED", "SYSTEM",
                    "DEVICE_REPORTED_OFFLINE", "设备代理" + agent.getAgentCode() + "主动上报离线");
            if (agent.getCurrentTaskId() != null) taskExceptionService.handleAgentOffline(agent);
            return;
        }

        // 离线恢复上报后自动置为在线并重新纳入候选集合，恢复事件写入设备事件（对应5.2.3业务规则7、TC_DEVICE_004）
        if (wasOffline) {
            deviceEventService.append(agent.getId(), "AGENT_ONLINE_RECOVERED", "SYSTEM",
                    null, "设备代理" + agent.getAgentCode() + "恢复上报，重新置为在线并纳入候选集合");
            if (agent.getCurrentTaskId() != null) {
                taskEventService.append(agent.getCurrentTaskId(), "AGENT_ONLINE_RECOVERED", "SYSTEM",
                        null, "设备代理" + agent.getAgentCode() + "恢复上报，重新置为在线并纳入候选集合");
            }
        }
    }
}
