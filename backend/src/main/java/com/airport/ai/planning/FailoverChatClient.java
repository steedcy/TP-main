package com.airport.ai.planning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 多模型优先级路由与自动故障切换客户端。
 * 支持：
 * <ul>
 *   <li>{@code AUTO_FAILOVER}：按已启用模型的顺位（第 1 顺位 → 第 2 顺位 → ...）依次尝试调用；
 *       仅当模型不可用（1003/1004）且剩余总预算充足时自动切换下一顺位，内容/协议错误（1002）不切换。</li>
 *   <li>{@code SINGLE_MODEL}：手动指定强制直连某一个模型（由 {@code activeModelId} 指定）。</li>
 *   <li>兼容历史模式：{@code PRIMARY_ONLY}（仅第 1 顺位）、{@code SECONDARY_ONLY}（仅第 2 顺位 / 兼容原双槽位测试）。</li>
 * </ul>
 */
@Component
@Primary
@ConditionalOnProperty(name = "app.planning-model.provider", havingValue = "moonshot")
public class FailoverChatClient implements PlanningChatClient {
    private static final Logger LOG = LoggerFactory.getLogger(FailoverChatClient.class);
    static final long MIN_SECONDARY_BUDGET_MS = 3000;
    private static final DateTimeFormatter TS_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));

    public static final String MODE_AUTO_FAILOVER = "AUTO_FAILOVER";
    public static final String MODE_SINGLE_MODEL = "SINGLE_MODEL";
    public static final String MODE_PRIMARY_ONLY = "PRIMARY_ONLY";
    public static final String MODE_SECONDARY_ONLY = "SECONDARY_ONLY";

    public record ManagedSlot(
            String id,
            String displayName,
            String baseUrl,
            String model,
            boolean enabled,
            ClaudeChatClient client) {
        public String apiKey() {
            return client != null ? client.apiKey() : "";
        }
    }

    private final PlanningChatClient primary;
    private final PlanningChatClient secondary;
    private final MoonshotChatClient moonshotPrimary;
    private final ClaudeChatClient claudeSecondary;
    private volatile List<ManagedSlot> orderedSlots = List.of();
    private volatile String activeModelId = "";
    private volatile boolean fallbackEnabled;
    private volatile String activeMode;
    private final Duration primaryTimeout;
    private final Duration secondaryTimeout;
    private final Duration totalBudget;

    private volatile String lastUsedSlot = "NONE";
    private volatile String lastUsedModel = "";
    private volatile String lastCallStatus = "尚未发生模型调用";
    private volatile String lastCallAt = "";

    @Autowired
    public FailoverChatClient(MoonshotChatClient primary, ObjectMapper mapper,
            @Value("${app.planning-model.fallback.enabled:true}") boolean fallbackEnabled,
            @Value("${app.planning-model.fallback.base-url:https://ai.axuremart.com/v1}") String baseUrl,
            @Value("${app.planning-model.fallback.api-key:}") String apiKey,
            @Value("${app.planning-model.fallback.model:gpt-6.1-sol}") String model,
            @Value("${app.planning-model.fallback.max-tokens:4096}") int maxTokens,
            @Value("${app.planning-model.fallback.timeout-ms:30000}") long secondaryTimeoutMs,
            @Value("${app.planning-model.fallback.primary-timeout-ms:30000}") long primaryTimeoutMs,
            @Value("${app.planning-model.timeout-ms:60000}") long totalBudgetMs) {
        this(primary, new ClaudeChatClient(mapper, baseUrl, apiKey, model, maxTokens, secondaryTimeoutMs),
                fallbackEnabled, primaryTimeoutMs, secondaryTimeoutMs, totalBudgetMs);
    }

    FailoverChatClient(PlanningChatClient primary, PlanningChatClient secondary,
                       long primaryTimeoutMs, long secondaryTimeoutMs, long totalBudgetMs) {
        this(primary, secondary, true, primaryTimeoutMs, secondaryTimeoutMs, totalBudgetMs);
    }

    FailoverChatClient(PlanningChatClient primary, PlanningChatClient secondary, boolean fallbackEnabled,
                       long primaryTimeoutMs, long secondaryTimeoutMs, long totalBudgetMs) {
        if (totalBudgetMs < 1 || totalBudgetMs > 60000 || primaryTimeoutMs < 1 || secondaryTimeoutMs < 1
                || primaryTimeoutMs >= totalBudgetMs) {
            throw new IllegalArgumentException("Invalid failover timeouts: primary must be shorter than the "
                    + "overall budget (maximum 60000 ms)");
        }
        this.primary = primary;
        this.secondary = secondary;
        this.moonshotPrimary = primary instanceof MoonshotChatClient m ? m : null;
        this.claudeSecondary = secondary instanceof ClaudeChatClient c ? c : null;
        this.fallbackEnabled = fallbackEnabled;
        this.activeMode = fallbackEnabled ? MODE_AUTO_FAILOVER : MODE_PRIMARY_ONLY;
        this.primaryTimeout = Duration.ofMillis(primaryTimeoutMs);
        this.secondaryTimeout = Duration.ofMillis(secondaryTimeoutMs);
        this.totalBudget = Duration.ofMillis(totalBudgetMs);
    }

    public synchronized void configureModels(List<ManagedSlot> slots, String mode, String activeModelId) {
        List<ManagedSlot> copy = slots == null ? List.of() : List.copyOf(slots);
        for (int i = 0; i < copy.size(); i++) {
            ManagedSlot slot = copy.get(i);
            if (slot.client() != null) {
                slot.client().setSlotTag("PRIORITY_" + (i + 1));
            }
        }
        this.orderedSlots = copy;
        this.activeModelId = activeModelId == null ? "" : activeModelId.trim();
        if (mode != null && !mode.isBlank()) {
            setActiveMode(mode);
        }
    }

    public List<ManagedSlot> orderedSlots() {
        return orderedSlots;
    }

    public String activeModelId() {
        return activeModelId;
    }

    public void setActiveModelId(String activeModelId) {
        this.activeModelId = activeModelId == null ? "" : activeModelId.trim();
    }

    public boolean isFallbackEnabled() { return fallbackEnabled; }

    public void setFallbackEnabled(boolean fallbackEnabled) {
        this.fallbackEnabled = fallbackEnabled;
        if (!MODE_SECONDARY_ONLY.equals(this.activeMode) && !MODE_SINGLE_MODEL.equals(this.activeMode)) {
            this.activeMode = fallbackEnabled ? MODE_AUTO_FAILOVER : MODE_PRIMARY_ONLY;
        }
    }

    public String activeMode() { return activeMode; }

    public void setActiveMode(String mode) {
        if (MODE_SINGLE_MODEL.equalsIgnoreCase(mode)) {
            this.activeMode = MODE_SINGLE_MODEL;
            this.fallbackEnabled = false;
        } else if (MODE_SECONDARY_ONLY.equalsIgnoreCase(mode)) {
            this.activeMode = MODE_SECONDARY_ONLY;
            this.fallbackEnabled = false;
        } else if (MODE_PRIMARY_ONLY.equalsIgnoreCase(mode)) {
            this.activeMode = MODE_PRIMARY_ONLY;
            this.fallbackEnabled = false;
        } else {
            this.activeMode = MODE_AUTO_FAILOVER;
            this.fallbackEnabled = true;
        }
    }

    public ClaudeChatClient claudeSecondary() { return claudeSecondary; }
    public String lastUsedSlot() { return lastUsedSlot; }
    public String lastUsedModel() { return lastUsedModel; }
    public String lastCallStatus() { return lastCallStatus; }
    public String lastCallAt() { return lastCallAt; }

    private String primaryModelName() {
        return moonshotPrimary != null && moonshotPrimary.model() != null ? moonshotPrimary.model() : "qwen4-max";
    }

    private String secondaryModelName() {
        return claudeSecondary != null && claudeSecondary.model() != null && !claudeSecondary.model().isBlank()
                ? claudeSecondary.model() : ClaudeChatClient.DEFAULT_MODEL;
    }

    private void recordCall(String slot, String modelName, String status) {
        this.lastUsedSlot = slot;
        this.lastUsedModel = modelName;
        this.lastCallStatus = status;
        this.lastCallAt = TS_FMT.format(Instant.now());
        PlanningModelCallContext.recordProvider(slot);
    }

    @Override
    public JsonNode complete(String instruction, Object input, String requestId) {
        return complete(instruction, input, requestId, totalBudget);
    }

    @Override
    public JsonNode complete(String instruction, Object input, String requestId, Duration budget) {
        Duration overall = budget.compareTo(totalBudget) < 0 ? budget : totalBudget;
        List<ManagedSlot> slots = this.orderedSlots;
        if (!slots.isEmpty()) {
            return completeWithManagedSlots(slots, instruction, input, requestId, overall);
        }
        return completeLegacyTwoSlot(instruction, input, requestId, overall);
    }

    private JsonNode completeWithManagedSlots(List<ManagedSlot> slots, String instruction, Object input,
                                              String requestId, Duration overall) {
        String mode = this.activeMode;

        if (MODE_SINGLE_MODEL.equals(mode)) {
            ManagedSlot target = findTargetSlot(slots, this.activeModelId);
            if (target == null) {
                throw MoonshotChatClient.CallFailure.unavailable("1004", "未找到指定的规划模型配置");
            }
            int idx = slots.indexOf(target);
            String slotTag = "PRIORITY_" + (idx + 1);
            try {
                JsonNode res = target.client().complete(instruction, input, requestId, overall);
                recordCall(slotTag, target.model(), "成功（手动指定直连：" + target.displayName() + "）");
                return res;
            } catch (MoonshotChatClient.CallFailure ex) {
                recordCall(slotTag, target.model(), "失败：" + ex.getMessage());
                throw ex;
            }
        }

        if (MODE_PRIMARY_ONLY.equals(mode)) {
            ManagedSlot first = slots.get(0);
            try {
                JsonNode res = first.client().complete(instruction, input, requestId, overall);
                recordCall("PRIORITY_1", first.model(), "成功（第1顺位直连）");
                return res;
            } catch (MoonshotChatClient.CallFailure ex) {
                recordCall("PRIORITY_1", first.model(), "失败：" + ex.getMessage());
                throw ex;
            }
        }

        if (MODE_SECONDARY_ONLY.equals(mode)) {
            int idx = slots.size() > 1 ? 1 : 0;
            ManagedSlot target = slots.get(idx);
            String slotTag = "PRIORITY_" + (idx + 1);
            try {
                JsonNode res = target.client().complete(instruction, input, requestId, overall);
                recordCall(slotTag, target.model(), "成功（指定第" + (idx + 1) + "顺位直连）");
                return res;
            } catch (MoonshotChatClient.CallFailure ex) {
                recordCall(slotTag, target.model(), "失败：" + ex.getMessage());
                throw ex;
            }
        }

        // AUTO_FAILOVER: 按顺位依次尝试所有已启用模型
        List<Integer> enabledIndices = new ArrayList<>();
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).enabled()) {
                enabledIndices.add(i);
            }
        }
        if (enabledIndices.isEmpty()) {
            throw MoonshotChatClient.CallFailure.unavailable("1004", "当前没有已启用的规划模型");
        }

        long started = System.nanoTime();
        List<String> failureReasons = new ArrayList<>();
        MoonshotChatClient.CallFailure lastFailure = null;
        String lastSlotTag = "PRIORITY_1";
        String lastModelName = slots.get(enabledIndices.get(0)).model();

        for (int pos = 0; pos < enabledIndices.size(); pos++) {
            int idx = enabledIndices.get(pos);
            ManagedSlot slot = slots.get(idx);
            String slotTag = "PRIORITY_" + (idx + 1);
            lastSlotTag = slotTag;
            lastModelName = slot.model();

            long elapsedMs = (System.nanoTime() - started) / 1_000_000;
            long remainingMs = overall.toMillis() - elapsedMs;
            if (pos > 0 && remainingMs < MIN_SECONDARY_BUDGET_MS) {
                LOG.warn("Planning model failover stopped before slot={} model={} remainingMs={}",
                        slotTag, slot.model(), remainingMs);
                break;
            }
            boolean isLast = (pos == enabledIndices.size() - 1);
            long capMs = isLast ? remainingMs : Math.min(remainingMs, primaryTimeout.toMillis());
            Duration deadline = Duration.ofMillis(Math.max(1000L, capMs));

            try {
                JsonNode res = slot.client().complete(instruction, input, requestId, deadline);
                String statusMsg = pos == 0
                        ? "成功（按顺位自动切换：第" + (idx + 1) + "顺位 " + slot.model() + " 命中）"
                        : "成功（前序模型不可用后自动切换至第" + (idx + 1) + "顺位 " + slot.model() + " 命中）";
                recordCall(slotTag, slot.model(), statusMsg);
                return res;
            } catch (MoonshotChatClient.CallFailure ex) {
                if (!ex.providerUnavailable()) {
                    recordCall(slotTag, slot.model(), "协议/内容不合规（1002，按规则不切换）：" + ex.getMessage());
                    throw ex;
                }
                lastFailure = ex;
                failureReasons.add("第" + (idx + 1) + "顺位(" + slot.model() + "): " + ex.getMessage());
                LOG.warn("Planning model slot={} model={} unavailable code={} reason={}, trying next slot",
                        slotTag, slot.model(), ex.code(), ex.getMessage());
            }
        }

        String summary = String.join("；", failureReasons);
        recordCall(lastSlotTag, lastModelName, "全部可用模型均失败：" + summary);
        String code = lastFailure != null ? lastFailure.code() : "1003";
        throw MoonshotChatClient.CallFailure.unavailable(code, "规划模型顺位调用均失败：" + summary);
    }

    private ManagedSlot findTargetSlot(List<ManagedSlot> slots, String modelId) {
        if (modelId != null && !modelId.isBlank()) {
            for (ManagedSlot s : slots) {
                if (modelId.equals(s.id())) {
                    return s;
                }
            }
        }
        for (ManagedSlot s : slots) {
            if (s.enabled()) {
                return s;
            }
        }
        return slots.isEmpty() ? null : slots.get(0);
    }

    private JsonNode completeLegacyTwoSlot(String instruction, Object input, String requestId, Duration overall) {
        String mode = this.activeMode;

        if (MODE_SECONDARY_ONLY.equals(mode)) {
            try {
                JsonNode res = secondary.complete(instruction, input, requestId, overall);
                recordCall("SECONDARY", secondaryModelName(), "成功（手动指定第二模型直连）");
                return res;
            } catch (MoonshotChatClient.CallFailure ex) {
                recordCall("SECONDARY", secondaryModelName(), "失败：" + ex.getMessage());
                throw ex;
            }
        }

        if (!fallbackEnabled || MODE_PRIMARY_ONLY.equals(mode)) {
            try {
                JsonNode res = primary.complete(instruction, input, requestId, overall);
                recordCall("PRIMARY", primaryModelName(), "成功（第一模型直连）");
                return res;
            } catch (MoonshotChatClient.CallFailure ex) {
                recordCall("PRIMARY", primaryModelName(), "失败：" + ex.getMessage());
                throw ex;
            }
        }

        long started = System.nanoTime();
        Duration firstDeadline = primaryTimeout.compareTo(overall) < 0 ? primaryTimeout : overall;
        try {
            JsonNode res = primary.complete(instruction, input, requestId, firstDeadline);
            recordCall("PRIMARY", primaryModelName(), "成功（主备模式：第一模型命中）");
            return res;
        } catch (MoonshotChatClient.CallFailure primaryFailure) {
            if (!primaryFailure.providerUnavailable()) {
                recordCall("PRIMARY", primaryModelName(), "协议/内容不合规（1002，按规则不切换）：" + primaryFailure.getMessage());
                throw primaryFailure;
            }
            long remainingMs = overall.toMillis() - (System.nanoTime() - started) / 1_000_000;
            if (remainingMs < MIN_SECONDARY_BUDGET_MS) {
                LOG.warn("Planning model failover skipped: primary code={} reason={} remainingMs={}",
                        primaryFailure.code(), primaryFailure.getMessage(), remainingMs);
                recordCall("PRIMARY", primaryModelName(), "失败且剩余预算不足以切换：" + primaryFailure.getMessage());
                throw primaryFailure;
            }
            Duration secondDeadline = Duration.ofMillis(Math.min(remainingMs, secondaryTimeout.toMillis()));
            LOG.warn("Planning model failover: primary code={} reason={} -> secondary timeoutMs={}",
                    primaryFailure.code(), primaryFailure.getMessage(), secondDeadline.toMillis());
            try {
                JsonNode result = secondary.complete(instruction, input, requestId, secondDeadline);
                LOG.info("Planning model served by secondary after primary failure code={}",
                        primaryFailure.code());
                recordCall("SECONDARY", secondaryModelName(),
                        "成功（第一模型不可用 [" + primaryFailure.getMessage() + "] 后自动切换第二模型命中）");
                return result;
            } catch (MoonshotChatClient.CallFailure secondaryFailure) {
                LOG.warn("Planning model secondary also failed code={} reason={}",
                        secondaryFailure.code(), secondaryFailure.getMessage());
                recordCall("SECONDARY", secondaryModelName(),
                        "主备均失败：主 [" + primaryFailure.getMessage() + "]，备 [" + secondaryFailure.getMessage() + "]");
                throw new MoonshotChatClient.CallFailure(secondaryFailure.code(),
                        primaryFailure.getMessage() + "；已切换第二备用模型，" + secondaryFailure.getMessage(),
                        secondaryFailure.providerUnavailable());
            }
        }
    }
}
