package com.airport.ai.device;

import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.device.dto.CreateDeviceRequest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registration and credential issuance commit together, before any child process starts. */
@Service
public class DeviceRegistrationService {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(DeviceRegistrationService.class);
    private final DeviceService devices;
    private final DeviceMapper mapper;
    private final DeviceAgentMapper agents;
    private final DeviceCredentialService credentials;
    private final ManagedSimulatorService simulators;
    private final ApplicationEventPublisher events;
    private final OperationLogService logs;

    public DeviceRegistrationService(DeviceService devices, DeviceMapper mapper, DeviceAgentMapper agents,
            DeviceCredentialService credentials, ManagedSimulatorService simulators,
            ApplicationEventPublisher events, OperationLogService logs) {
        this.devices = devices; this.mapper = mapper; this.agents = agents;
        this.credentials = credentials; this.simulators = simulators; this.events = events; this.logs = logs;
    }

    @Transactional
    public Device create(CreateDeviceRequest request, User operator) {
        if (Boolean.TRUE.equals(request.getIsSimulator())) {
            if (request.getAccessEndpoint() == null || request.getAccessEndpoint().isBlank()) {
                request.setAccessEndpoint(simulators.allocateEndpoint(request.getDeviceCode()));
                if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive())
                    org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override public void afterCompletion(int status) { simulators.releaseReservation(request.getDeviceCode()); }
                            });
            }
            if (request.getAccessCredentialRef() == null || request.getAccessCredentialRef().isBlank())
                request.setAccessCredentialRef("device-token:" + request.getDeviceCode());
        }
        Device device = devices.create(request, operator);
        credentials.rotate(device.getDeviceCode());
        logs.record(operator.getId(), operator.getUsername(), operator.getRole(), "DEVICE_TOKEN_ISSUE", device.getDeviceCode(), "SUCCESS", null);
        Device saved = devices.getByCode(device.getDeviceCode());
        if (Boolean.TRUE.equals(saved.getIsSimulator())) queue(saved, operator);
        return saved;
    }

    @Transactional
    public void updateStatus(String deviceCode, String status, User operator) {
        Device device = mapper.findByDeviceCodeForUpdate(deviceCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_NOT_FOUND));
        if ("ACTIVE".equals(status) && "INACTIVE".equals(device.getDeviceStatus()) && isManagedSimulator(device)) {
            if (PENDING_STATES.contains(device.getOnboardingStatus())) {
                throw new BusinessException(ErrorCode.DATA_CONCURRENCY_CONFLICT, "自动接入正在执行，请稍后重试");
            }
            requireIdle(device);
            devices.activateForManagedOnboarding(device.getId(), operator);
            device.setDeviceStatus("ACTIVE");
            if (!credentials.hasUsableToken(device)) {
                credentials.rotate(deviceCode);
                recordTokenAudit(operator, "DEVICE_TOKEN_AUTO_REISSUE", deviceCode);
            }
            queue(device, operator);
            return;
        }
        devices.updateStatus(device.getId(), status, operator);
    }

    private boolean isManagedSimulator(Device device) {
        return Boolean.TRUE.equals(device.getIsSimulator())
                && simulators.isEnabled()
                && simulators.isManagedEndpoint(device.getAccessEndpoint());
    }

    @Transactional
    public void retry(String code, User operator) {
        Device device = requireRestartable(code);
        if (!Boolean.TRUE.equals(device.getIsSimulator()))
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "真实设备请手工配置令牌后连接测试");
        if (!credentials.hasUsableToken(device)) {
            credentials.rotate(code);
            recordTokenAudit(operator, "DEVICE_TOKEN_AUTO_REISSUE", code);
        }
        queue(device, operator);
    }

    @Transactional
    public SimulatorSyncResult syncOnStartup(boolean reissueTokens) {
        if (!simulators.isEnabled()) {
            return new SimulatorSyncResult("STARTUP_SELF_HEAL", 0, 0, 0, 0, java.util.List.of());
        }
        if (!credentials.isEncryptionKeyConfigured()) {
            LOG.warn("未配置DEVICE_CREDENTIAL_ENCRYPTION_KEY，跳过启动时托管仿真体令牌同步自愈");
            return new SimulatorSyncResult("STARTUP_SELF_HEAL", 0, 0, 0, 0, java.util.List.of());
        }
        return syncManagedSimulators(reissueTokens, true, systemOperator(), "STARTUP_SELF_HEAL");
    }

    @Transactional
    public SimulatorSyncResult syncManagedSimulators(boolean reissueTokens, boolean skipAlive, User operator, String triggerSource) {
        if (!simulators.isEnabled()) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "仿真进程管理已关闭，请启用DEVICE_SIMULATOR_MANAGEMENT_ENABLED");
        }
        if (!credentials.isEncryptionKeyConfigured()) {
            throw new BusinessException(ErrorCode.DEVICE_CREDENTIAL_KEY_NOT_CONFIGURED,
                    "请先配置DEVICE_CREDENTIAL_ENCRYPTION_KEY（建议至少32个随机字符）");
        }
        User actor = operator != null ? operator : systemOperator();
        java.util.List<Device> candidates = mapper.findActiveSimulators();
        java.util.List<SimulatorSyncItem> items = new java.util.ArrayList<>();
        int queued = 0;
        int reissued = 0;
        int skipped = 0;

        for (Device candidate : candidates) {
            String code = candidate.getDeviceCode();
            if (!simulators.isManagedEndpoint(candidate.getAccessEndpoint())) {
                skipped++;
                items.add(new SimulatorSyncItem(code, "SKIPPED", false, "非本机托管仿真体，跳过自动同步"));
                continue;
            }
            if (skipAlive && simulators.isAlive(code)) {
                skipped++;
                items.add(new SimulatorSyncItem(code, "SKIPPED", false, "仿真进程已在线运行"));
                continue;
            }
            Device device = mapper.findByDeviceCodeForUpdate(code).orElse(null);
            if (device == null || !"ACTIVE".equals(device.getDeviceStatus())) {
                skipped++;
                items.add(new SimulatorSyncItem(code, "SKIPPED", false, "设备非启用状态"));
                continue;
            }
            if (PENDING_STATES.contains(device.getOnboardingStatus())) {
                skipped++;
                items.add(new SimulatorSyncItem(code, "SKIPPED", false, "自动接入正在执行"));
                continue;
            }
            String blockingReason = findBlockingReason(device);
            if (blockingReason != null) {
                skipped++;
                items.add(new SimulatorSyncItem(code, "SKIPPED", false, blockingReason));
                continue;
            }
            boolean tokenReissued = reissueTokens || !credentials.hasUsableToken(device);
            if (tokenReissued) {
                credentials.rotate(code);
                String auditType = "STARTUP_SELF_HEAL".equals(triggerSource)
                        ? "DEVICE_TOKEN_AUTO_REISSUE" : "DEVICE_TOKEN_ROTATE";
                recordTokenAudit(actor, auditType, code);
                reissued++;
            }
            queue(device, actor);
            queued++;
            items.add(new SimulatorSyncItem(code, "QUEUED", tokenReissued,
                    tokenReissued ? "已重签发令牌并下发同步" : "已复用有效令牌并触发下发同步"));
        }

        if (!candidates.isEmpty()) {
            java.util.Map<String, Object> summary = new java.util.LinkedHashMap<>();
            summary.put("triggerSource", triggerSource);
            summary.put("total", candidates.size());
            summary.put("queued", queued);
            summary.put("reissued", reissued);
            summary.put("skipped", skipped);
            logs.record(actor.getId(), actor.getUsername(), actor.getRole(),
                    "DEVICE_TOKEN_SYNC", "MANAGED_SIMULATORS", "SUCCESS", null, summary);
            LOG.info("Managed simulator token sync [{}]: total={}, queued={}, reissued={}, skipped={}",
                    triggerSource, candidates.size(), queued, reissued, skipped);
        }
        return new SimulatorSyncResult(triggerSource, candidates.size(), queued, reissued, skipped, items);
    }

    private String findBlockingReason(Device device) {
        return agents.findByDeviceId(device.getId()).map(agent -> {
            if ("ARCHIVED".equals(agent.getAgentStatus())) return "已归档代理不可恢复";
            if (agent.getCurrentTaskId() != null || "BUSY".equals(agent.getWorkStatus())
                    || agents.countActiveTaskAssignments(agent.getId()) > 0) {
                return "设备存在进行中任务，跳过同步";
            }
            return null;
        }).orElse(null);
    }

    private void recordTokenAudit(User operator, String action, String deviceCode) {
        User actor = operator != null ? operator : systemOperator();
        logs.record(actor.getId(), actor.getUsername(), actor.getRole(), action, deviceCode, "SUCCESS", null);
    }

    private static User systemOperator() {
        User system = new User();
        system.setUsername("SYSTEM");
        system.setRole("SYSTEM_ADMIN");
        return system;
    }

    public record SimulatorSyncItem(String deviceCode, String status, boolean tokenReissued, String message) {}

    public record SimulatorSyncResult(String triggerSource, int total, int queued, int reissued, int skipped,
                                      java.util.List<SimulatorSyncItem> items) {}

    @Transactional
    public DeviceCredentialService.IssuedToken rotate(String code, User operator) {
        Device device = requireRestartable(code);
        DeviceCredentialService.IssuedToken issued = credentials.rotate(code);
        logs.record(operator.getId(), operator.getUsername(), operator.getRole(), "DEVICE_TOKEN_ROTATE", code, "SUCCESS", null);
        if (Boolean.TRUE.equals(device.getIsSimulator())) queue(device, operator);
        return issued;
    }

    Device requireRestartable(String code) {
        Device device = mapper.findByDeviceCodeForUpdate(code)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_NOT_FOUND));
        if (!"ACTIVE".equals(device.getDeviceStatus()))
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "设备须为启用状态");
        if (PENDING_STATES.contains(device.getOnboardingStatus()))
            throw new BusinessException(ErrorCode.DATA_CONCURRENCY_CONFLICT, "自动接入正在执行，请稍后重试");
        requireIdle(device);
        return device;
    }

    private static final java.util.Set<String> PENDING_STATES = java.util.Set.of("PENDING", "STARTING", "CONNECTING", "BINDING");

    void requireIdle(Device device) {
        agents.findByDeviceId(device.getId()).ifPresent(agent -> {
            if ("ARCHIVED".equals(agent.getAgentStatus()))
                throw new BusinessException(ErrorCode.DEVICE_AGENT_ALREADY_EXISTS, "已归档代理不可恢复");
            if (agent.getCurrentTaskId() != null || "BUSY".equals(agent.getWorkStatus())
                    || agents.countActiveTaskAssignments(agent.getId()) > 0)
                throw new BusinessException(ErrorCode.DEVICE_HAS_ACTIVE_TASK, "设备存在进行中任务，不可重启或轮换令牌");
        });
    }

    private void queue(Device device, User operator) {
        agents.findByDeviceId(device.getId()).flatMap(agent -> agents.findByIdForUpdate(agent.getId())).ifPresent(agent -> {
            if (agent.getCurrentTaskId() != null || "BUSY".equals(agent.getWorkStatus())
                    || agents.countActiveTaskAssignments(agent.getId()) > 0)
                throw new BusinessException(ErrorCode.DEVICE_HAS_ACTIVE_TASK, "设备存在进行中任务，不可重启或轮换令牌");
            agent.setAgentStatus("DISABLED");
            agent.setOnlineStatus("OFFLINE");
            agents.update(agent);
        });
        mapper.updateOnboarding(device.getId(), "PENDING", "等待启动仿真体并验证连接");
        device.setOnboardingStatus("PENDING");
        device.setOnboardingMessage("等待启动仿真体并验证连接");
        User actor = new User();
        actor.setId(operator.getId()); actor.setUsername(operator.getUsername()); actor.setRole(operator.getRole());
        events.publishEvent(new DeviceOnboardingRequestedEvent(device.getDeviceCode(), actor));
    }
}
