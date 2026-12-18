package com.airport.ai.device;

import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.device.dto.CreateDeviceRequest;
import com.airport.ai.device.dto.UpdateDeviceRequest;
import com.airport.ai.common.PageResult;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * 对应5.2.1设备档案与连接测试、5.2.2设备代理生命周期管理。接入总量上限为TBD-01拍板结论：
 * 演示配置≤10，系统性能设计上限≤30，做成可配置项而非硬编码常量。
 */
@Service
public class DeviceService {

    private final DeviceMapper deviceMapper;
    private final DeviceAgentMapper deviceAgentMapper;
    private final OperationLogService operationLogService;
    private final DeviceEventService deviceEventService;
    private final DeviceAdapterClient deviceAdapterClient;
    private final ApplicationEventPublisher eventPublisher;
    private final int maxAccessObjectsSystem;
    private final DeviceCapabilityMapper deviceCapabilityMapper;
    private final com.airport.ai.task.TaskExceptionService taskExceptionService;
    private final java.util.Set<String> presetAreas;
    private final com.airport.ai.devicetype.CapabilityTemplateMapper capabilityTemplateMapper;
    private final com.airport.ai.task.TerminalMapMapper terminalMapMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ManagedSimulatorService simulators;

    public DeviceService(DeviceMapper deviceMapper,
                          DeviceAgentMapper deviceAgentMapper,
                          OperationLogService operationLogService,
                          DeviceEventService deviceEventService,
                          DeviceAdapterClient deviceAdapterClient,
                          ApplicationEventPublisher eventPublisher,
                          @Value("${app.device.max-access-objects-system:30}") int maxAccessObjectsSystem,
                          DeviceCapabilityMapper deviceCapabilityMapper,
                          @org.springframework.context.annotation.Lazy com.airport.ai.task.TaskExceptionService taskExceptionService,
                          @Value("${app.device.preset-areas:隔离区内,隔离区外}") String presetAreas,
                          com.airport.ai.devicetype.CapabilityTemplateMapper capabilityTemplateMapper) {
        this(deviceMapper, deviceAgentMapper, operationLogService, deviceEventService, deviceAdapterClient,
                eventPublisher, maxAccessObjectsSystem, deviceCapabilityMapper, taskExceptionService,
                presetAreas, capabilityTemplateMapper, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DeviceService(DeviceMapper deviceMapper,
                          DeviceAgentMapper deviceAgentMapper,
                          OperationLogService operationLogService,
                          DeviceEventService deviceEventService,
                          DeviceAdapterClient deviceAdapterClient,
                          ApplicationEventPublisher eventPublisher,
                          @Value("${app.device.max-access-objects-system:30}") int maxAccessObjectsSystem,
                          DeviceCapabilityMapper deviceCapabilityMapper,
                          @org.springframework.context.annotation.Lazy com.airport.ai.task.TaskExceptionService taskExceptionService,
                          @Value("${app.device.preset-areas:隔离区内,隔离区外}") String presetAreas,
                          com.airport.ai.devicetype.CapabilityTemplateMapper capabilityTemplateMapper,
                          com.airport.ai.task.TerminalMapMapper terminalMapMapper) {
        this.capabilityTemplateMapper = capabilityTemplateMapper;
        this.terminalMapMapper = terminalMapMapper;
        this.deviceCapabilityMapper = deviceCapabilityMapper;
        this.taskExceptionService = taskExceptionService;
        this.presetAreas = java.util.Arrays.stream(presetAreas.split(",")).map(String::trim)
                .filter(v -> !v.isEmpty()).collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        this.deviceMapper = deviceMapper;
        this.deviceAgentMapper = deviceAgentMapper;
        this.operationLogService = operationLogService;
        this.deviceEventService = deviceEventService;
        this.deviceAdapterClient = deviceAdapterClient;
        this.eventPublisher = eventPublisher;
        this.maxAccessObjectsSystem = maxAccessObjectsSystem;
    }

    @Transactional
    public Device create(CreateDeviceRequest request, User operator) {
        if (deviceMapper.existsByDeviceCode(request.getDeviceCode())) {
            throw new BusinessException(ErrorCode.DEVICE_CODE_TAKEN, "设备编码已存在：" + request.getDeviceCode());
        }
        requirePresetArea(request.getAreaCode());
        validateAreaCoordinateConsistency(request.getAreaCode(), request.getPositionX(), request.getPositionY());
        // 接入总量上限（对应5.2.1业务规则5、TBD-01拍板结论），按系统性能设计上限校验，可配置，已删除设备不计入
        long currentCount = deviceMapper.countByDeviceStatusNot("DELETED");
        if (currentCount >= maxAccessObjectsSystem) {
            throw new BusinessException(ErrorCode.ACCESS_OBJECT_LIMIT_EXCEEDED,
                    "接入对象数量已达上限(" + maxAccessObjectsSystem + ")");
        }
        // 仿真体必须指定所模拟的设备类型（对应5.2.1业务规则4）
        if (Boolean.TRUE.equals(request.getIsSimulator())) {
            if (!"SIMULATOR".equals(request.getDeviceTypeCode())) {
                throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "仿真设备档案的deviceTypeCode必须为SIMULATOR");
            }
            String simulatedType = request.getSimulatedDeviceType();
            if (simulatedType == null || !java.util.Set.of("SMART_DISPLAY", "BAGGAGE_SCANNER",
                    "FLIGHT_DELAY_BOARD", "MOBILE_ROBOT").contains(simulatedType)) {
                throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR,
                        "仿真设备必须指定有效的simulatedDeviceType");
            }
        } else if ("SIMULATOR".equals(request.getDeviceTypeCode())) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "SIMULATOR类型档案必须标记为仿真设备");
        }

        Device device = new Device();
        device.setDeviceCode(request.getDeviceCode());
        device.setDeviceName(com.airport.ai.common.XssSanitizer.escapeHtml(request.getDeviceName()));
        device.setDeviceTypeCode(request.getDeviceTypeCode());
        device.setIsSimulator(Boolean.TRUE.equals(request.getIsSimulator()));
        device.setSimulatedDeviceType(request.getSimulatedDeviceType());
        device.setAreaCode(request.getAreaCode());
        device.setPositionX(request.getPositionX());
        device.setPositionY(request.getPositionY());
        device.setAccessEndpoint(request.getAccessEndpoint());
        device.setAccessCredentialRef(request.getAccessCredentialRef());
        device.setStatusReportInterval(request.getStatusReportInterval());
        device.setRemark(com.airport.ai.common.XssSanitizer.escapeHtml(request.getRemark()));
        device.setCreatedBy(operator.getUsername());
        device.setUpdatedBy(operator.getUsername());
        deviceMapper.insert(device);
        Device saved = device;
        if (Boolean.TRUE.equals(saved.getIsSimulator())) {
            loadSimulatorProfile(saved);
        }

        java.util.Map<String, Object> detail = new java.util.LinkedHashMap<>();
        detail.put("action", "CREATE");
        detail.put("deviceName", saved.getDeviceName());
        detail.put("deviceTypeCode", saved.getDeviceTypeCode());
        detail.put("accessEndpoint", saved.getAccessEndpoint());
        detail.put("accessCredentialRef", saved.getAccessCredentialRef());
        detail.put("before", null);
        detail.put("after", deviceSummary(saved));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "DEVICE_CREATE", saved.getDeviceCode(), "SUCCESS", null, detail);
        return saved;
    }

    public PageResult<Device> list(String deviceTypeCode, String onlineFilter, String keyword, int page, int size) {
        PageHelper.startPage(page, size);
        String safeKeyword = (keyword == null || keyword.isBlank()) ? null : escapeLike(keyword.trim());
        java.util.List<Device> result = deviceMapper.searchPaged(
                (deviceTypeCode == null || deviceTypeCode.isBlank()) ? null : deviceTypeCode,
                safeKeyword,
                (onlineFilter == null || onlineFilter.isBlank()) ? null : onlineFilter);
        return PageResult.of(new PageInfo<>(result));
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\")
                  .replace("%", "\\%")
                  .replace("_", "\\_");
    }

    public Device get(Long deviceId) {
        return deviceMapper.findById(deviceId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_NOT_FOUND));
    }

    public Device getByCode(String deviceCode) {
        return deviceMapper.findByDeviceCode(deviceCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_NOT_FOUND));
    }

    public Device updateByCode(String deviceCode, UpdateDeviceRequest request, User operator) {
        return update(getByCode(deviceCode).getId(), request, operator);
    }

    public Device testConnectionByCode(String deviceCode, User operator) {
        return testConnection(getByCode(deviceCode).getId(), operator);
    }

    public void updateStatusByCode(String deviceCode, String status, User operator) {
        updateStatus(getByCode(deviceCode).getId(), status, operator);
    }

    public void deleteByCode(String deviceCode, User operator) {
        delete(getByCode(deviceCode).getId(), operator);
    }

    @Transactional
    public DeviceAgent createAgentByCode(String deviceCode, User operator) {
        return createAgent(getByCode(deviceCode).getId(), operator);
    }

    /** 修改接入参数（接口地址或凭据标识）后连接测试结果重置为未测试（对应5.2.1备选路径3a） */
    @Transactional
    public Device update(Long deviceId, UpdateDeviceRequest request, User operator) {
        Device device = get(deviceId);
        java.util.Map<String, Object> before = deviceSummary(device);
        boolean credentialChanged = request.getAccessCredentialRef() != null
                && !request.getAccessCredentialRef().isBlank()
                && !device.getAccessCredentialRef().equals(request.getAccessCredentialRef());
        boolean endpointChanged = !device.getAccessEndpoint().equals(request.getAccessEndpoint());

        if (!java.util.Objects.equals(device.getAreaCode(), request.getAreaCode())) {
            requirePresetArea(request.getAreaCode());
        }
        validateAreaCoordinateConsistency(request.getAreaCode(), request.getPositionX(), request.getPositionY());
        boolean simulatorLocationChanged = Boolean.TRUE.equals(device.getIsSimulator())
                && (!sameDecimal(device.getPositionX(), request.getPositionX())
                || !sameDecimal(device.getPositionY(), request.getPositionY())
                || !java.util.Objects.equals(device.getAreaCode(), request.getAreaCode()));
        if (simulatorLocationChanged && shouldSyncSimulatorLocation(device)
                && request.getPositionX() != null && request.getPositionY() != null && request.getAreaCode() != null) {
            // Synchronize the running source of heartbeats before persisting the profile, so the next
            // heartbeat reports the new coordinates instead of restoring the simulator's old position.
            try {
                deviceAdapterClient.updateSimulatorLocation(device, request.getPositionX(), request.getPositionY(), request.getAreaCode());
            } catch (DeviceAdapterException ex) {
                throw new BusinessException(ErrorCode.DEVICE_OFFLINE,
                        "仿真体当前离线或不可达，无法同步位置坐标（" + ex.getMessage() + "）；请确认仿真体在线或先停用后再编辑");
            }
        }
        String previousDeviceName = device.getDeviceName();
        device.setDeviceName(com.airport.ai.common.XssSanitizer.escapeHtml(request.getDeviceName()));
        device.setAreaCode(request.getAreaCode());
        device.setPositionX(request.getPositionX());
        device.setPositionY(request.getPositionY());
        device.setAccessEndpoint(request.getAccessEndpoint());
        if (credentialChanged) {
            device.setAccessCredentialRef(request.getAccessCredentialRef());
        }
        device.setStatusReportInterval(request.getStatusReportInterval());
        device.setRemark(com.airport.ai.common.XssSanitizer.escapeHtml(request.getRemark()));
        device.setUpdatedBy(operator.getUsername());
        device.setUpdatedAt(java.time.LocalDateTime.now());

        // 修改接入参数（接口地址或凭据）后连接测试结果重置为未测试（对应5.2.1备选路径3a）
        if (endpointChanged || credentialChanged) {
            device.setConnectionTestStatus("UNTESTED");
            device.setConnectionTestResult(null);
        }

        deviceMapper.update(device);
        if (terminalMapMapper != null && isBaggageScannerDevice(device)
                && !java.util.Objects.equals(previousDeviceName, device.getDeviceName())
                && device.getDeviceName() != null && !device.getDeviceName().isBlank()) {
            terminalMapMapper.updatePoiNameByLinkedDeviceCode(device.getDeviceCode(), device.getDeviceName() + "测量点");
        }
        Device saved = device;
        java.util.Map<String, Object> detail = new java.util.LinkedHashMap<>();
        detail.put("action", "UPDATE");
        detail.put("deviceName", saved.getDeviceName());
        detail.put("accessEndpoint", saved.getAccessEndpoint());
        detail.put("accessCredentialRef", saved.getAccessCredentialRef());
        detail.put("credentialChanged", credentialChanged);
        detail.put("before", before);
        detail.put("after", deviceSummary(saved));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "DEVICE_UPDATE", saved.getDeviceCode(), "SUCCESS", null, detail);
        return saved;
    }

    /** Validate identity and one valid state snapshot from the configured device endpoint. */
    public void checkConnectionReadiness(Device device) {
        deviceAdapterClient.testConnection(device);
    }

    @Transactional
    public Device testConnection(Long deviceId, User operator) {
        Device device = get(deviceId);
        if ("DELETED".equals(device.getDeviceStatus())) {
            throw new BusinessException(ErrorCode.DEVICE_NOT_FOUND, "设备已删除，不可测试");
        }
        long startedAt = System.nanoTime();
        try {
            var health = deviceAdapterClient.testConnection(device);
            device.setPositionX(health.getLocation().getX());
            device.setPositionY(health.getLocation().getY());
            syncIsolationAreaFromCoordinate(device, health.getLocation().getY());
            device.setConnectionTestStatus("PASSED");
            device.setConnectionTestResult("身份、协议版本及状态快照校验通过");
        } catch (RuntimeException ex) {
            device.setConnectionTestStatus("FAILED");
            if ("INACTIVE".equals(device.getDeviceStatus()) && isManagedSimulator(device)
                    && !simulators.isAlive(device.getDeviceCode())) {
                device.setConnectionTestResult("托管仿真体当前处于停用状态，仿真进程已停止；请直接点击「启用」自动启动仿真体并完成连接验证");
            } else {
                device.setConnectionTestResult(ex.getMessage() == null ? "设备连接测试失败" : ex.getMessage());
            }
        }
        device.setConnectionTestDurationMs((System.nanoTime() - startedAt) / 1_000_000L);
        deviceMapper.update(device);
        Device saved = device;
        java.util.Map<String, Object> testDetail = new java.util.LinkedHashMap<>();
        testDetail.put("action", "CONNECTION_TEST");
        testDetail.put("connectionTestStatus", saved.getConnectionTestStatus());
        testDetail.put("connectionTestResult", saved.getConnectionTestResult());
        testDetail.put("durationMs", saved.getConnectionTestDurationMs());
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "DEVICE_CONNECTION_TEST", saved.getDeviceCode(), saved.getConnectionTestStatus().equals("PASSED") ? "SUCCESS" : "FAILED", null, testDetail);
        return saved;
    }

    /** 创建设备代理前置要求连接测试通过（对应5.2.1规则2），一设备仅对应一启用代理（对应5.2.2规则1） */
    @Transactional
    public DeviceAgent createAgent(Long deviceId, User operator) {
        Device device = get(deviceId);
        if (java.util.Set.of("PENDING", "STARTING", "CONNECTING").contains(device.getOnboardingStatus())) {
            throw new BusinessException(ErrorCode.DATA_CONCURRENCY_CONFLICT, "自动接入正在执行，请等待连接验证完成");
        }
        if (!"PASSED".equals(device.getConnectionTestStatus())) {
            throw new BusinessException(ErrorCode.DEVICE_CONNECTION_TEST_FAILED);
        }
        // 设备已存在启用代理时不重复创建，仅刷新代理绑定信息（对应5.2.2备选路径2a）
        DeviceAgent agent = deviceAgentMapper.findByDeviceId(deviceId)
                .map(existing -> {
                    if ("ARCHIVED".equals(existing.getAgentStatus())) {
                        throw new BusinessException(ErrorCode.DEVICE_AGENT_ALREADY_EXISTS,
                                "设备代理已归档，归档后不可恢复");
                    }
                    boolean wasDisabled = "DISABLED".equals(existing.getAgentStatus());
                    java.util.Map<String, Object> beforeAgent = agentSummary(existing);
                    existing.setAgentStatus("ENABLED");
                    deviceAgentMapper.update(existing);
                    if (wasDisabled) {
                        deviceEventService.append(existing.getId(), "AGENT_ENABLED", "OPERATOR", null,
                                "配置管理员" + operator.getUsername() + "重新启用设备代理" + existing.getAgentCode());
                        java.util.Map<String, Object> enableDetail = new java.util.LinkedHashMap<>();
                        enableDetail.put("action", "ENABLE");
                        enableDetail.put("before", beforeAgent);
                        enableDetail.put("after", agentSummary(existing));
                        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                                "DEVICE_AGENT_ENABLE", existing.getAgentCode(), "SUCCESS", null, enableDetail);
                    }
                    return existing;
                })
                .orElseGet(() -> {
                    DeviceAgent createdAgent = new DeviceAgent();
                    createdAgent.setAgentCode("AGT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
                    createdAgent.setDeviceId(deviceId);
                    deviceAgentMapper.insert(createdAgent);
                    DeviceAgent saved = createdAgent;
                    deviceEventService.append(saved.getId(), "AGENT_CREATED", "OPERATOR", null,
                            "配置管理员" + operator.getUsername() + "为设备" + device.getDeviceCode() + "创建启用代理");
                    java.util.Map<String, Object> createDetail = new java.util.LinkedHashMap<>();
                    createDetail.put("action", "CREATE");
                    createDetail.put("before", null);
                    createDetail.put("after", agentSummary(saved));
                    operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                            "DEVICE_AGENT_CREATE", saved.getAgentCode(), "SUCCESS", null, createDetail);
                    return saved;
                });
        eventPublisher.publishEvent(new DeviceAgentBindingRequestedEvent(agent.getId()));
        return agent;
    }

    /**
     * 停用设备：同步停用其代理（对应5.2.1备选路径5a、5.2.2业务规则3）。
     * 代理停用前若存在占用中的任务步骤，按5.5.3异常恢复流程处理后再释放占用——本模块只做占用释放，
     * 真正的候选切换/重新规划判断属于5.5执行监督模块职责范围，此处先记录事件供该模块后续接管。
     */
    @Transactional
    public void updateStatus(Long deviceId, String status, User operator) {
        Device device = get(deviceId);
        if ("DELETED".equals(device.getDeviceStatus())) {
            throw new BusinessException(ErrorCode.DEVICE_NOT_FOUND, "设备已删除，不可变更状态");
        }
        if ("ACTIVE".equals(status) && "INACTIVE".equals(device.getDeviceStatus())
                && !"PASSED".equals(device.getConnectionTestStatus())) {
            throw new BusinessException(ErrorCode.DEVICE_CONNECTION_TEST_FAILED, "启用前须连接测试通过，请先执行连接测试");
        }
        if ("INACTIVE".equals(status)) {
            releaseAgentOccupation(device);
        }
        String beforeStatus = device.getDeviceStatus();
        device.setDeviceStatus(status);
        device.setUpdatedBy(operator.getUsername());
        device.setUpdatedAt(java.time.LocalDateTime.now());
        deviceMapper.update(device);

        if ("INACTIVE".equals(status)) {
            deviceAgentMapper.findByDeviceId(deviceId).ifPresent(agent -> {
                if (!"ARCHIVED".equals(agent.getAgentStatus())) {
                    agent.setAgentStatus("DISABLED");
                    agent.setOnlineStatus("OFFLINE");
                    deviceAgentMapper.update(agent);
                    deviceEventService.append(agent.getId(), "AGENT_DISABLED", "OPERATOR", null,
                            "设备" + device.getDeviceCode() + "被停用，代理同步停用（对应5.2.1备选路径5a）");
                }
            });
        }
        if ("ACTIVE".equals(status)) {
            deviceAgentMapper.findByDeviceId(deviceId).ifPresent(agent -> {
                if ("DISABLED".equals(agent.getAgentStatus())) {
                    java.util.Map<String, Object> beforeAgent = agentSummary(agent);
                    agent.setAgentStatus("ENABLED");
                    deviceAgentMapper.update(agent);
                    deviceEventService.append(agent.getId(), "AGENT_ENABLED", "OPERATOR", null,
                            "设备" + device.getDeviceCode() + "重新启用，代理同步启用并恢复绑定");
                    java.util.Map<String, Object> agentDetail = new java.util.LinkedHashMap<>();
                    agentDetail.put("action", "ENABLE");
                    agentDetail.put("before", beforeAgent);
                    agentDetail.put("after", agentSummary(agent));
                    operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                            "DEVICE_AGENT_ENABLE", agent.getAgentCode(), "SUCCESS", null, agentDetail);
                    eventPublisher.publishEvent(new DeviceAgentBindingRequestedEvent(agent.getId()));
                }
            });
        }
        java.util.Map<String, Object> statusDetail = new java.util.LinkedHashMap<>();
        statusDetail.put("action", "STATUS_CHANGE");
        statusDetail.put("before", java.util.Map.of("deviceStatus", beforeStatus == null ? "" : beforeStatus));
        statusDetail.put("after", java.util.Map.of("deviceStatus", status));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "DEVICE_STATUS_CHANGE", device.getDeviceCode() + " -> " + status, "SUCCESS", null, statusDetail);
    }

    /**
     * 托管仿真体从 INACTIVE 重新启用时先激活档案，代理仍保持停用态，待自动接入拉起仿真体并
     * 连接测试通过后再由 DeviceOnboardingWorker 统一恢复代理绑定（防止停用-重连死锁且不绕过连接校验）。
     */
    @Transactional
    public void activateForManagedOnboarding(Long deviceId, User operator) {
        Device device = get(deviceId);
        if ("DELETED".equals(device.getDeviceStatus())) {
            throw new BusinessException(ErrorCode.DEVICE_NOT_FOUND, "设备已删除，不可变更状态");
        }
        String beforeStatus = device.getDeviceStatus();
        device.setDeviceStatus("ACTIVE");
        device.setUpdatedBy(operator.getUsername());
        device.setUpdatedAt(java.time.LocalDateTime.now());
        deviceMapper.update(device);
        java.util.Map<String, Object> statusDetail = new java.util.LinkedHashMap<>();
        statusDetail.put("action", "STATUS_CHANGE");
        statusDetail.put("before", java.util.Map.of("deviceStatus", beforeStatus == null ? "" : beforeStatus));
        statusDetail.put("after", java.util.Map.of("deviceStatus", "ACTIVE"));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "DEVICE_STATUS_CHANGE", device.getDeviceCode() + " -> ACTIVE", "SUCCESS", null, statusDetail);
    }

    static boolean sameDecimal(java.math.BigDecimal a, java.math.BigDecimal b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.compareTo(b) == 0;
    }

    private boolean isManagedSimulator(Device device) {
        return Boolean.TRUE.equals(device.getIsSimulator())
                && simulators != null
                && simulators.isEnabled()
                && simulators.isManagedEndpoint(device.getAccessEndpoint());
    }

    private boolean shouldSyncSimulatorLocation(Device device) {
        if (!"ACTIVE".equals(device.getDeviceStatus())) {
            return false;
        }
        if (isManagedSimulator(device)) {
            return simulators.isAlive(device.getDeviceCode());
        }
        return true;
    }

    void setSimulators(ManagedSimulatorService simulators) {
        this.simulators = simulators;
    }

    /**
     * 存在进行中任务（待分配、降级执行中、执行中）的设备不得删除（对应5.2.1业务规则6）。
     * 以设备代理当前占用（current_task_id非空）作为判断依据：占用中即代理正服务于某个尚未
     * 完成/失败/终止的任务步骤，与"待分配/降级执行中/执行中"三种进行中任务状态是同一回事的另一面。
     *
     * 实现为逻辑删除而非物理DELETE：5.2.2业务规则"代理归档后不可恢复，仅保留历史记录"要求
     * device_agents记录不能物理消失，而device_agents.device_id对devices.id有外键约束，
     * 物理删除devices记录会与"保留代理历史记录"这一要求直接冲突（违反外键约束）。
     * 故删除动作实为device_status置为DELETED的软删除，列表查询按需过滤即可。
     */
    @Transactional
    public void delete(Long deviceId, User operator) {
        Device device = get(deviceId);
        java.util.Map<String, Object> beforeDevice = deviceSummary(device);
        deviceAgentMapper.findByDeviceId(deviceId).ifPresent(agent -> {
            if (agent.getCurrentTaskId() != null || deviceAgentMapper.countActiveTaskAssignments(agent.getId()) > 0) {
                throw new BusinessException(ErrorCode.DEVICE_HAS_ACTIVE_TASK);
            }
            java.util.Map<String, Object> beforeAgent = agentSummary(agent);
            agent.setAgentStatus("ARCHIVED");
            agent.setOnlineStatus("OFFLINE");
            deviceAgentMapper.update(agent);
            deviceEventService.append(agent.getId(), "AGENT_ARCHIVED", "OPERATOR", null,
                    "设备" + device.getDeviceCode() + "被删除，代理同步归档，不可恢复");
            java.util.Map<String, Object> archiveDetail = new java.util.LinkedHashMap<>();
            archiveDetail.put("action", "ARCHIVE");
            archiveDetail.put("before", beforeAgent);
            archiveDetail.put("after", agentSummary(agent));
            operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                    "DEVICE_AGENT_ARCHIVE", agent.getAgentCode(), "SUCCESS", null, archiveDetail);
        });
        device.setDeviceStatus("DELETED");
        device.setUpdatedBy(operator.getUsername());
        device.setUpdatedAt(java.time.LocalDateTime.now());
        deviceMapper.update(device);
        if (terminalMapMapper != null && isBaggageScannerDevice(device)) {
            terminalMapMapper.deletePoiByLinkedDeviceCode(device.getDeviceCode());
        }
        java.util.Map<String, Object> deleteDetail = new java.util.LinkedHashMap<>();
        deleteDetail.put("action", "DELETE");
        deleteDetail.put("before", beforeDevice);
        deleteDetail.put("after", null);
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "DEVICE_DELETE", device.getDeviceCode(), "SUCCESS", null, deleteDetail);
    }

    private boolean isBaggageScannerDevice(Device device) {
        return device != null && ("BAGGAGE_SCANNER".equals(device.getDeviceTypeCode())
                || "BAGGAGE_SCANNER".equals(device.getSimulatedDeviceType()));
    }

    private java.util.Map<String, Object> deviceSummary(Device d) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("deviceCode", d.getDeviceCode());
        m.put("deviceName", d.getDeviceName());
        m.put("deviceTypeCode", d.getDeviceTypeCode());
        m.put("deviceStatus", d.getDeviceStatus());
        m.put("areaCode", d.getAreaCode());
        m.put("positionX", d.getPositionX());
        m.put("positionY", d.getPositionY());
        m.put("accessEndpoint", d.getAccessEndpoint());
        m.put("accessCredentialRef", d.getAccessCredentialRef());
        m.put("statusReportInterval", d.getStatusReportInterval());
        m.put("connectionTestStatus", d.getConnectionTestStatus());
        m.put("isSimulator", d.getIsSimulator());
        m.put("simulatedDeviceType", d.getSimulatedDeviceType());
        m.put("remark", d.getRemark());
        return m;
    }

    private java.util.Map<String, Object> agentSummary(DeviceAgent a) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("agentCode", a.getAgentCode());
        m.put("agentStatus", a.getAgentStatus());
        m.put("onlineStatus", a.getOnlineStatus());
        m.put("workStatus", a.getWorkStatus());
        m.put("currentTaskId", a.getCurrentTaskId());
        return m;
    }

    private void requirePresetArea(String areaCode) {
        if (areaCode == null || !presetAreas.contains(areaCode)) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR,
                    "所属区域须为预置区域：" + String.join("、", presetAreas));
        }
    }

    /**
     * 校验设备所属隔离区与物理坐标的一致性：
     * - 隔离区内（候机区）：0 ≤ Y < 235
     * - 隔离区外（值机区）：341 < Y ≤ 600
     * - 候机楼地图水平范围：0 ≤ X ≤ 2000
     */
    static void validateAreaCoordinateConsistency(String areaCode, java.math.BigDecimal positionX, java.math.BigDecimal positionY) {
        if (!"隔离区内".equals(areaCode) && !"隔离区外".equals(areaCode)) {
            return;
        }
        if (positionX != null) {
            double x = positionX.doubleValue();
            if (x < 0.0 || x > 2000.0) {
                throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR,
                        "设备物理坐标 X 须位于候机楼地图范围内（0 ≤ X ≤ 2000），当前 X=" + positionX);
            }
        }
        if (positionY != null) {
            double y = positionY.doubleValue();
            if ("隔离区内".equals(areaCode) && (y < 0.0 || y >= com.airport.ai.task.SpatialRuleConfig.HOLDING_ZONE_MAX_Y)) {
                throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR,
                        "所属区域为「隔离区内」时，物理坐标 Y 须位于候机区范围内（0 ≤ Y < "
                                + (int) com.airport.ai.task.SpatialRuleConfig.HOLDING_ZONE_MAX_Y + "），当前 Y=" + positionY);
            }
            if ("隔离区外".equals(areaCode) && (y <= com.airport.ai.task.SpatialRuleConfig.CHECKIN_HALL_MIN_Y || y > 600.0)) {
                throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR,
                        "所属区域为「隔离区外」时，物理坐标 Y 须位于值机区范围内（"
                                + (int) com.airport.ai.task.SpatialRuleConfig.CHECKIN_HALL_MIN_Y + " < Y ≤ 600），当前 Y=" + positionY);
            }
        }
    }

    private static void syncIsolationAreaFromCoordinate(Device device, java.math.BigDecimal positionY) {
        if (positionY == null || device == null) return;
        String currentArea = device.getAreaCode();
        if (!"隔离区内".equals(currentArea) && !"隔离区外".equals(currentArea)) return;
        double y = positionY.doubleValue();
        if (y >= 0.0 && y < com.airport.ai.task.SpatialRuleConfig.HOLDING_ZONE_MAX_Y) {
            device.setAreaCode("隔离区内");
        } else if (y > com.airport.ai.task.SpatialRuleConfig.CHECKIN_HALL_MIN_Y && y <= 600.0) {
            device.setAreaCode("隔离区外");
        }
    }

    public java.util.Set<String> presetAreas() {
        return presetAreas;
    }

    /**
     * 仿真体能力画像加载（SRS_F003.R04、5.2.4A业务规则4）：继承所模拟设备类型的全部启用标准能力模板，
     * 并加载仿真状态生成能力。均为未测试，须逐项能力测试通过后才可启用。幂等，返回新增能力数。
     */
    int loadSimulatorProfile(Device device) {
        int added = 0;
        loadSimulatorStatusCapability(device);
        if (device.getSimulatedDeviceType() == null) return added;
        for (com.airport.ai.devicetype.CapabilityTemplate t
                : capabilityTemplateMapper.findByDeviceTypeCode(device.getSimulatedDeviceType())) {
            if (!"ACTIVE".equals(t.getTemplateStatus())
                    || deviceCapabilityMapper.existsByDeviceIdAndCapabilityCode(device.getId(), t.getTemplateCode())) {
                continue;
            }
            DeviceCapability c = new DeviceCapability();
            c.setDeviceId(device.getId());
            c.setTemplateId(t.getId());
            c.setCapabilityCode(t.getTemplateCode());
            c.setCapabilityName(t.getTemplateName());
            c.setCapabilityType(t.getCapabilityType());
            c.setInputParams(t.getInputParams());
            c.setOutputParams(t.getOutputParams());
            c.setCapabilityDescription(t.getTemplateDescription());
            deviceCapabilityMapper.insert(c);
            t.setUsageCount((t.getUsageCount() == null ? 0 : t.getUsageCount()) + 1);
            capabilityTemplateMapper.update(t);
            added++;
        }
        return added;
    }

    /** 对既有仿真体重新加载继承能力（可重复，仅补缺），供配置管理员使用并留操作记录 */
    @Transactional
    public int reloadSimulatorProfile(String deviceCode, User operator) {
        Device device = getByCode(deviceCode);
        if (!Boolean.TRUE.equals(device.getIsSimulator())) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "仅仿真体可加载继承能力画像");
        }
        int added = loadSimulatorProfile(device);
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "DEVICE_PROFILE_RELOAD", device.getDeviceCode() + " +" + added, "SUCCESS", null);
        return added;
    }

    /** 仿真体加载仿真状态生成能力（SRS_F003.R04、DEF-S3-020），初始为未测试，须能力测试通过后才可启用 */
    void loadSimulatorStatusCapability(Device device) {
        if (deviceCapabilityMapper.existsByDeviceIdAndCapabilityCode(device.getId(), "CAP_SIM_STATUS")) {
            return;
        }
        DeviceCapability capability = new DeviceCapability();
        capability.setDeviceId(device.getId());
        capability.setCapabilityCode("CAP_SIM_STATUS");
        capability.setCapabilityName("仿真状态生成");
        capability.setCapabilityType("CAP_SIM_STATUS");
        capability.setInputParams("[]");
        capability.setOutputParams("[]");
        capability.setCapabilityDescription("仿真体生成并上报模拟设备状态");
        deviceCapabilityMapper.insert(capability);
    }

    /**
     * 停用设备时先释放代理占用（SRS_F003.R06）：占用中的任务步骤按5.5.3异常恢复流程处理
     * （候选切换/重新规划/转人工），再清除代理占用并记录设备事件。
     */
    private void releaseAgentOccupation(Device device) {
        deviceAgentMapper.findByDeviceId(device.getId()).ifPresent(agent -> {
            if ("ARCHIVED".equals(agent.getAgentStatus())) return;
            Long taskId = agent.getCurrentTaskId();
            agent.setAgentStatus("DISABLED");
            agent.setOnlineStatus("OFFLINE");
            deviceAgentMapper.update(agent);
            // 占用以步骤关联为准：待分配阶段current_task_id可能仍为空，但关联已存在（DEF-S3-077）
            int released = taskExceptionService.handleAgentDisabled(agent);
            if (taskId != null || released > 0) {
                agent.setCurrentTaskId(null);
                agent.setCurrentStepSeq(null);
                agent.setWorkStatus("IDLE");
                deviceAgentMapper.update(agent);
                deviceEventService.append(agent.getId(), "AGENT_OCCUPATION_RELEASED", "OPERATOR", null,
                        "设备" + device.getDeviceCode() + "停用，已按异常恢复流程处理" + released + "个进行中步骤并释放占用");
            }
        });
    }
}
