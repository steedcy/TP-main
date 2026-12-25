package com.airport.ai.planning;

import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.AeadCryptoHelper;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.CredentialMasker;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.device.SystemSettingMapper;
import com.airport.ai.taskdef.TaskDefinitionMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 规划模型多条目配置与运行时热切换服务（支持任意多个“模型 + 独立 API 地址 + 独立 API Key”及顺位调整）。
 * 所有密钥均使用 ChaCha20-Poly1305 AEAD 加密后持久化在 {@code system_settings} 中，接口与日志仅返回脱敏摘要。
 */
@Service
public class PlanningModelConfigService {
    private static final Logger LOG = LoggerFactory.getLogger(PlanningModelConfigService.class);

    public static final String DEFAULT_QWEN_BASE_URL = "https://maas.qianwenaiapi.com/compatible-mode/v1";

    static final String KEY_MODELS_JSON = "planning.models.json";
    static final String KEY_ACTIVE_MODEL_ID = "planning.active.model_id";
    static final String KEY_MOONSHOT_BASE_URL = "planning.moonshot.base_url";
    static final String KEY_MOONSHOT_MODEL = "planning.moonshot.model";
    static final String KEY_MOONSHOT_API_KEY = "planning.moonshot.api_key";
    static final String KEY_FALLBACK_ENABLED = "planning.fallback.enabled";
    static final String KEY_ACTIVE_MODE = "planning.active.mode";
    static final String KEY_CLAUDE_BASE_URL = "planning.claude.base_url";
    static final String KEY_CLAUDE_MODEL = "planning.claude.model";
    static final String KEY_CLAUDE_API_KEY = "planning.claude.api_key";
    private static final String ENC_PREFIX = "ENC:";

    private final SystemSettingMapper settings;
    private final OperationLogService operationLogService;
    private final ObjectMapper mapper;
    private final MoonshotChatClient moonshotClient;
    private final FailoverChatClient failoverClient;
    private final MoonshotModelService liveModelService;
    @Autowired(required = false)
    private com.airport.ai.task.TerminalMapMapper terminalMapMapper;
    private final byte[] cipherKey;
    private final int defaultMaxTokens;
    private final long defaultPerModelTimeoutMs;
    private final String defaultEnvQwenKey;
    private final String defaultEnvMoonshotKey;
    private final String defaultEnvFallbackKey;

    @Value("${app.planning-model.fallback.active-mode:AUTO_FAILOVER}")
    private String defaultActiveMode = FailoverChatClient.MODE_AUTO_FAILOVER;

    /** Legacy test-compatible constructor (preserves existing unit test signatures). */
    public PlanningModelConfigService(SystemSettingMapper settings,
                                      OperationLogService operationLogService,
                                      TaskDefinitionMapper definitions,
                                      ObjectMapper mapper,
                                      MoonshotChatClient moonshotBean,
                                      FailoverChatClient failoverBean,
                                      MoonshotModelService modelServiceBean,
                                      String encryptionKey,
                                      String moonshotBaseUrl,
                                      String moonshotApiKey,
                                      String moonshotModel,
                                      int moonshotMaxTokens,
                                      boolean fallbackEnabled,
                                      String claudeBaseUrl,
                                      String claudeApiKey,
                                      String claudeModel,
                                      int claudeMaxTokens,
                                      long claudeTimeoutMs,
                                      long primaryTimeoutMs,
                                      long totalTimeoutMs) {
        this(settings, operationLogService, definitions, mapper, moonshotBean, failoverBean, modelServiceBean,
                encryptionKey, DEFAULT_QWEN_BASE_URL, "", 4096,
                moonshotBaseUrl, moonshotApiKey, moonshotModel, moonshotMaxTokens,
                fallbackEnabled, claudeBaseUrl, claudeApiKey, claudeModel, claudeMaxTokens,
                claudeTimeoutMs, primaryTimeoutMs, totalTimeoutMs);
    }

    @Autowired
    public PlanningModelConfigService(SystemSettingMapper settings,
                                      OperationLogService operationLogService,
                                      TaskDefinitionMapper definitions,
                                      ObjectMapper mapper,
                                      @Autowired(required = false) MoonshotChatClient moonshotBean,
                                      @Autowired(required = false) FailoverChatClient failoverBean,
                                      @Autowired(required = false) MoonshotModelService modelServiceBean,
                                      @Value("${app.device.credential-encryption-key:}") String encryptionKey,
                                      @Value("${app.planning-model.qwen.base-url:https://maas.qianwenaiapi.com/compatible-mode/v1}") String qwenBaseUrl,
                                      @Value("${app.planning-model.qwen.api-key:}") String qwenApiKey,
                                      @Value("${app.planning-model.qwen.max-tokens:4096}") int qwenMaxTokens,
                                      @Value("${app.planning-model.moonshot.base-url:https://maas.qianwenaiapi.com/compatible-mode/v1}") String moonshotBaseUrl,
                                      @Value("${app.planning-model.moonshot.api-key:}") String moonshotApiKey,
                                      @Value("${app.planning-model.moonshot.model:qwen4-max}") String moonshotModel,
                                      @Value("${app.planning-model.moonshot.max-tokens:4096}") int moonshotMaxTokens,
                                      @Value("${app.planning-model.fallback.enabled:true}") boolean fallbackEnabled,
                                      @Value("${app.planning-model.fallback.base-url:https://ai.axuremart.com/v1}") String claudeBaseUrl,
                                      @Value("${app.planning-model.fallback.api-key:}") String claudeApiKey,
                                      @Value("${app.planning-model.fallback.model:gpt-6.1-sol}") String claudeModel,
                                      @Value("${app.planning-model.fallback.max-tokens:4096}") int claudeMaxTokens,
                                      @Value("${app.planning-model.fallback.timeout-ms:30000}") long claudeTimeoutMs,
                                      @Value("${app.planning-model.fallback.primary-timeout-ms:30000}") long primaryTimeoutMs,
                                      @Value("${app.planning-model.timeout-ms:60000}") long totalTimeoutMs) {
        this.settings = settings;
        this.operationLogService = operationLogService;
        this.mapper = mapper;
        this.defaultMaxTokens = Math.max(1, qwenMaxTokens > 0 ? qwenMaxTokens : claudeMaxTokens);
        this.defaultPerModelTimeoutMs = Math.max(1000L, Math.min(claudeTimeoutMs, 60000L));
        String keyMaterial = (encryptionKey == null || encryptionKey.isBlank())
                ? "tip-planning-model-local-key" : encryptionKey;
        this.cipherKey = sha256(keyMaterial);
        this.moonshotClient = moonshotBean != null ? moonshotBean
                : new MoonshotChatClient(mapper, moonshotBaseUrl, moonshotApiKey, moonshotModel,
                        moonshotMaxTokens, totalTimeoutMs);
        this.failoverClient = failoverBean != null ? failoverBean
                : new FailoverChatClient(this.moonshotClient, mapper, fallbackEnabled,
                        claudeBaseUrl, claudeApiKey, claudeModel, claudeMaxTokens,
                        claudeTimeoutMs, primaryTimeoutMs, totalTimeoutMs);
        String effectiveQwenUrl = (qwenBaseUrl == null || qwenBaseUrl.isBlank()) ? DEFAULT_QWEN_BASE_URL : qwenBaseUrl.trim();
        String effectiveQwenKey = qwenApiKey == null ? "" : qwenApiKey.trim();
        this.defaultEnvQwenKey = effectiveQwenKey;
        this.defaultEnvMoonshotKey = moonshotApiKey == null ? "" : moonshotApiKey.trim();
        this.defaultEnvFallbackKey = claudeApiKey == null ? "" : claudeApiKey.trim();
        List<FailoverChatClient.ManagedSlot> defaults = buildDefaultSlots(
                effectiveQwenUrl, effectiveQwenKey, claudeBaseUrl, claudeApiKey, claudeModel);
        this.failoverClient.configureModels(defaults,
                fallbackEnabled ? FailoverChatClient.MODE_AUTO_FAILOVER : FailoverChatClient.MODE_SINGLE_MODEL,
                defaults.isEmpty() ? "" : defaults.get(0).id());
        this.liveModelService = modelServiceBean != null ? modelServiceBean
                : new MoonshotModelService(this.failoverClient, definitions, mapper);
    }

    private List<FailoverChatClient.ManagedSlot> buildDefaultSlots(
            String qwenBaseUrl, String qwenApiKey,
            String fallbackBaseUrl, String fallbackApiKey, String fallbackModel) {
        String fbUrl = (fallbackBaseUrl == null || fallbackBaseUrl.isBlank())
                ? ClaudeChatClient.DEFAULT_BASE_URL : fallbackBaseUrl.trim();
        String fbModel = (fallbackModel == null || fallbackModel.isBlank())
                ? ClaudeChatClient.DEFAULT_MODEL : fallbackModel.trim();
        String fbKey = fallbackApiKey == null ? "" : fallbackApiKey.trim();

        List<FailoverChatClient.ManagedSlot> list = new ArrayList<>();
        list.add(createSlot("qwen-qwen4-max", "千问 Qwen4-Max", qwenBaseUrl, "qwen4-max", qwenApiKey, true));
        list.add(createSlot("qwen-kimi-k3-1-pro", "千问 Kimi-K3.1-Pro", qwenBaseUrl, "kimi-k3.1-pro", qwenApiKey, true));
        list.add(createSlot("qwen-deepseek-v4-1-flash", "千问 DeepSeek-V4.1-Flash", qwenBaseUrl, "deepseek-v4.1-flash", qwenApiKey, true));
        list.add(createSlot("fallback-gpt-6-1-sol", "备用 " + fbModel, fbUrl, fbModel, fbKey, true));
        return list;
    }

    private FailoverChatClient.ManagedSlot createSlot(String id, String displayName, String baseUrl,
                                                      String model, String apiKey, boolean enabled) {
        ClaudeChatClient client = new ClaudeChatClient(mapper, baseUrl, apiKey, model,
                defaultMaxTokens, defaultPerModelTimeoutMs);
        String name = (displayName == null || displayName.isBlank()) ? model : displayName.trim();
        return new FailoverChatClient.ManagedSlot(id, name, client.baseUrl(), client.model(), enabled, client);
    }

    @PostConstruct
    public void loadStoredSettings() {
        if (this.terminalMapMapper != null && this.liveModelService != null) {
            this.liveModelService.setTerminalMapMapper(this.terminalMapMapper);
        }
        try {
            String modelsJson = findOrNull(KEY_MODELS_JSON);
            String storedMode = findOrNull(KEY_ACTIVE_MODE);
            String storedActiveId = findOrNull(KEY_ACTIVE_MODEL_ID);
            String targetMode = (storedMode != null && !storedMode.isBlank()) ? storedMode : defaultActiveMode;

            if (modelsJson != null && !modelsJson.isBlank()) {
                List<PersistedModelEntry> entries = mapper.readValue(modelsJson, new TypeReference<>() {});
                List<FailoverChatClient.ManagedSlot> loaded = new ArrayList<>();
                for (PersistedModelEntry entry : entries) {
                    if (entry == null || entry.model() == null || entry.model().isBlank()) continue;
                    String decryptedKey = decryptIfPresent(entry.apiKey());
                    String id = (entry.id() == null || entry.id().isBlank())
                            ? "model-" + UUID.randomUUID().toString().substring(0, 8)
                            : entry.id().trim();
                    String effectiveKey = (decryptedKey != null && !decryptedKey.isBlank())
                            ? decryptedKey
                            : resolveEnvFallbackKey(id, entry.baseUrl());
                    loaded.add(createSlot(id, entry.displayName(), entry.baseUrl(), entry.model(),
                            effectiveKey,
                            entry.enabled() == null || entry.enabled()));
                }
                if (!loaded.isEmpty()) {
                    String activeId = (storedActiveId != null && !storedActiveId.isBlank())
                            ? storedActiveId : loaded.get(0).id();
                    failoverClient.configureModels(loaded, targetMode, activeId);
                    syncLegacyClients(loaded);
                    return;
                }
            }

            // 尚未保存过新版多模型列表时：保留默认 5 顺位列表，并将历史已保存的第二模型密钥（若有）继承到第 5 顺位 gpt-6.1-sol
            String legacyClaudeUrl = findOrNull(KEY_CLAUDE_BASE_URL);
            String legacyClaudeModel = findOrNull(KEY_CLAUDE_MODEL);
            String legacyClaudeKey = decryptIfPresent(findOrNull(KEY_CLAUDE_API_KEY));
            List<FailoverChatClient.ManagedSlot> current = new ArrayList<>(failoverClient.orderedSlots());
            if (!current.isEmpty() && (legacyClaudeKey != null && !legacyClaudeKey.isBlank())) {
                int lastIdx = current.size() - 1;
                FailoverChatClient.ManagedSlot last = current.get(lastIdx);
                if (last.apiKey().isBlank()) {
                    String url = (legacyClaudeUrl != null && !legacyClaudeUrl.isBlank()) ? legacyClaudeUrl : last.baseUrl();
                    String mdl = (legacyClaudeModel != null && !legacyClaudeModel.isBlank()) ? legacyClaudeModel : last.model();
                    current.set(lastIdx, createSlot(last.id(), last.displayName(), url, mdl, legacyClaudeKey, last.enabled()));
                }
            }
            String activeId = (storedActiveId != null && !storedActiveId.isBlank())
                    ? storedActiveId
                    : (current.isEmpty() ? "" : current.get(0).id());
            failoverClient.configureModels(current, targetMode, activeId);
            syncLegacyClients(current);
        } catch (Exception ex) {
            LOG.warn("Skipped loading persisted planning model settings: {}", ex.getMessage());
        }
    }

    private String resolveEnvFallbackKey(String slotId, String baseUrl) {
        String idLower = slotId == null ? "" : slotId.toLowerCase(java.util.Locale.ROOT);
        String urlLower = baseUrl == null ? "" : baseUrl.toLowerCase(java.util.Locale.ROOT);
        if (idLower.startsWith("fallback") || idLower.contains("claude") || urlLower.contains("axuremart")) {
            return defaultEnvFallbackKey;
        }
        if (idLower.startsWith("qwen") || urlLower.contains("qianwen") || urlLower.contains("dashscope")) {
            return !defaultEnvQwenKey.isBlank() ? defaultEnvQwenKey : defaultEnvMoonshotKey;
        }
        if (!defaultEnvMoonshotKey.isBlank()) {
            return defaultEnvMoonshotKey;
        }
        return defaultEnvQwenKey;
    }

    private void syncLegacyClients(List<FailoverChatClient.ManagedSlot> slots) {
        if (slots == null || slots.isEmpty()) return;
        FailoverChatClient.ManagedSlot first = slots.get(0);
        try {
            moonshotClient.reconfigure(first.baseUrl(), first.apiKey(), first.model());
        } catch (Exception ignored) {
            // Keep running even if legacy client URL constraint differs
        }
        ClaudeChatClient claude = failoverClient.claudeSecondary();
        if (claude != null) {
            FailoverChatClient.ManagedSlot fallbackSlot = slots.get(slots.size() - 1);
            try {
                claude.reconfigure(fallbackSlot.baseUrl(), fallbackSlot.apiKey(), fallbackSlot.model());
            } catch (Exception ignored) {
                // Ignore
            }
        }
    }

    public Map<String, Object> currentView() {
        List<FailoverChatClient.ManagedSlot> slots = failoverClient.orderedSlots();
        List<Map<String, Object>> modelViews = new ArrayList<>();
        for (int i = 0; i < slots.size(); i++) {
            FailoverChatClient.ManagedSlot s = slots.get(i);
            String key = s.apiKey();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", s.id());
            item.put("priority", i + 1);
            item.put("displayName", s.displayName());
            item.put("baseUrl", s.baseUrl());
            item.put("model", s.model());
            item.put("enabled", s.enabled());
            item.put("apiKeyConfigured", !key.isBlank());
            item.put("apiKeyMasked", key.isBlank() ? "" : CredentialMasker.mask(key));
            modelViews.add(item);
        }

        FailoverChatClient.ManagedSlot first = slots.isEmpty() ? null : slots.get(0);
        FailoverChatClient.ManagedSlot last = slots.size() > 1 ? slots.get(slots.size() - 1) : null;
        ClaudeChatClient claude = failoverClient.claudeSecondary();
        String primaryKey = first != null ? first.apiKey() : moonshotClient.apiKey();
        String secondaryKey = last != null ? last.apiKey() : (claude != null ? claude.apiKey() : "");

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("activeMode", failoverClient.activeMode());
        view.put("activeModelId", failoverClient.activeModelId());
        view.put("fallbackEnabled", failoverClient.isFallbackEnabled());
        view.put("models", modelViews);
        // 兼容历史字段
        view.put("moonshotBaseUrl", first != null ? first.baseUrl() : moonshotClient.baseUrl());
        view.put("moonshotModel", first != null ? first.model() : moonshotClient.model());
        view.put("moonshotKeyConfigured", !primaryKey.isBlank());
        view.put("moonshotApiKeyMasked", primaryKey.isBlank() ? "" : CredentialMasker.mask(primaryKey));
        view.put("claudeBaseUrl", last != null ? last.baseUrl() : (claude != null ? claude.baseUrl() : ClaudeChatClient.DEFAULT_BASE_URL));
        view.put("claudeModel", last != null ? last.model() : (claude != null && !claude.model().isBlank() ? claude.model() : ClaudeChatClient.DEFAULT_MODEL));
        view.put("claudeKeyConfigured", !secondaryKey.isBlank());
        view.put("claudeApiKeyMasked", secondaryKey.isBlank() ? "" : CredentialMasker.mask(secondaryKey));
        view.put("lastUsedSlot", failoverClient.lastUsedSlot());
        view.put("lastUsedModel", failoverClient.lastUsedModel());
        view.put("lastCallStatus", failoverClient.lastCallStatus());
        view.put("lastCallAt", failoverClient.lastCallAt());
        return view;
    }

    public Map<String, Object> update(UpdateRequest req, User operator) {
        if (req == null) {
            throw new BusinessException(ErrorCode.PARAM_MISSING, "配置参数不能为空");
        }
        if (req.models() != null) {
            return updateMultiModels(req, operator);
        }
        return updateLegacyTwoSlot(req, operator);
    }

    private Map<String, Object> updateMultiModels(UpdateRequest req, User operator) {
        List<ModelItemRequest> items = req.models();
        if (items == null || items.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "至少需要保留一个规划模型配置");
        }
        Map<String, Object> beforeSummary = modelConfigSummary(
                failoverClient.activeMode(), failoverClient.activeModelId(),
                failoverClient.isFallbackEnabled(), failoverClient.orderedSlots());
        Map<String, FailoverChatClient.ManagedSlot> existingById = new HashMap<>();
        for (FailoverChatClient.ManagedSlot s : failoverClient.orderedSlots()) {
            existingById.put(s.id(), s);
        }

        List<FailoverChatClient.ManagedSlot> nextSlots = new ArrayList<>();
        List<PersistedModelEntry> toPersist = new ArrayList<>();
        try {
            for (int i = 0; i < items.size(); i++) {
                ModelItemRequest item = items.get(i);
                if (item == null || item.model() == null || item.model().isBlank()) {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 个模型的模型名称不能为空");
                }
                if (item.baseUrl() == null || item.baseUrl().isBlank()) {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 个模型的 API 地址不能为空");
                }
                String id = (item.id() == null || item.id().isBlank())
                        ? "model-" + UUID.randomUUID().toString().substring(0, 8)
                        : item.id().trim();
                FailoverChatClient.ManagedSlot prev = existingById.get(id);
                String resolvedKey;
                if (Boolean.TRUE.equals(item.clearApiKey())) {
                    resolvedKey = "";
                } else if (item.apiKey() != null && !item.apiKey().isBlank()) {
                    resolvedKey = item.apiKey().trim();
                } else {
                    resolvedKey = prev != null ? prev.apiKey() : "";
                }
                boolean enabled = item.enabled() == null || item.enabled();
                FailoverChatClient.ManagedSlot slot = createSlot(
                        id, item.displayName(), item.baseUrl().trim(), item.model().trim(), resolvedKey, enabled);
                nextSlots.add(slot);
                toPersist.add(new PersistedModelEntry(
                        slot.id(),
                        slot.displayName(),
                        slot.baseUrl(),
                        slot.model(),
                        resolvedKey.isBlank() ? "" : encrypt(resolvedKey),
                        slot.enabled()));
            }
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, ex.getMessage());
        }

        String nextMode = FailoverChatClient.MODE_AUTO_FAILOVER;
        String nextActiveModelId = nextSlots.get(0).id();

        failoverClient.configureModels(nextSlots, nextMode, nextActiveModelId);
        syncLegacyClients(nextSlots);

        String actor = operator != null ? operator.getUsername() : "system";
        try {
            String json = mapper.writeValueAsString(toPersist);
            settings.upsert(KEY_MODELS_JSON, json, actor);
        } catch (Exception ex) {
            throw new IllegalStateException("无法序列化规划模型配置", ex);
        }
        settings.upsert(KEY_ACTIVE_MODE, failoverClient.activeMode(), actor);
        settings.upsert(KEY_ACTIVE_MODEL_ID, failoverClient.activeModelId(), actor);
        settings.upsert(KEY_FALLBACK_ENABLED, String.valueOf(failoverClient.isFallbackEnabled()), actor);

        if (operator != null && operationLogService != null) {
            StringBuilder sb = new StringBuilder();
            sb.append("mode=").append(failoverClient.activeMode());
            if (FailoverChatClient.MODE_SINGLE_MODEL.equals(failoverClient.activeMode())) {
                sb.append(", activeModelId=").append(failoverClient.activeModelId());
            }
            sb.append(", models=[");
            for (int i = 0; i < nextSlots.size(); i++) {
                FailoverChatClient.ManagedSlot s = nextSlots.get(i);
                if (i > 0) sb.append(", ");
                sb.append("#").append(i + 1).append(":")
                        .append(s.model())
                        .append("(enabled=").append(s.enabled())
                        .append(", key=").append(s.apiKey().isBlank() ? "UNSET" : CredentialMasker.mask(s.apiKey()))
                        .append(")");
            }
            sb.append("]");
            Map<String, Object> afterSummary = modelConfigSummary(
                    failoverClient.activeMode(), failoverClient.activeModelId(),
                    failoverClient.isFallbackEnabled(), failoverClient.orderedSlots());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("action", "UPDATE");
            detail.put("before", beforeSummary);
            detail.put("after", afterSummary);
            operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                    "PLANNING_MODEL_CONFIG_UPDATE", sb.toString(), "SUCCESS", null, detail);
        }
        return currentView();
    }

    private Map<String, Object> updateLegacyTwoSlot(UpdateRequest req, User operator) {
        Map<String, Object> beforeSummary = modelConfigSummary(
                failoverClient.activeMode(), failoverClient.activeModelId(),
                failoverClient.isFallbackEnabled(), failoverClient.orderedSlots());
        ClaudeChatClient claude = failoverClient.claudeSecondary();
        String nextKimiUrl = blankOr(req.moonshotBaseUrl(), moonshotClient.baseUrl());
        String nextKimiModel = blankOr(req.moonshotModel(),
                moonshotClient.model() == null || moonshotClient.model().isBlank() ? "qwen4-max" : moonshotClient.model());
        String nextKimiKey = Boolean.TRUE.equals(req.clearMoonshotApiKey()) ? ""
                : (req.moonshotApiKey() != null && !req.moonshotApiKey().isBlank()
                        ? req.moonshotApiKey().trim() : moonshotClient.apiKey());

        String currentClaudeUrl = claude != null ? claude.baseUrl() : ClaudeChatClient.DEFAULT_BASE_URL;
        String currentClaudeModel = claude != null && !claude.model().isBlank() ? claude.model() : ClaudeChatClient.DEFAULT_MODEL;
        String currentClaudeKey = claude != null ? claude.apiKey() : "";
        String nextClaudeUrl = blankOr(req.claudeBaseUrl(), currentClaudeUrl);
        String nextClaudeModel = blankOr(req.claudeModel(), currentClaudeModel);
        String nextClaudeKey = Boolean.TRUE.equals(req.clearClaudeApiKey()) ? ""
                : (req.claudeApiKey() != null && !req.claudeApiKey().isBlank()
                        ? req.claudeApiKey().trim() : currentClaudeKey);
        boolean nextFallback = req.fallbackEnabled() != null
                ? req.fallbackEnabled()
                : (!nextClaudeKey.isBlank() || failoverClient.isFallbackEnabled());
        String nextMode = req.activeMode();
        if (nextMode == null || nextMode.isBlank()) {
            nextMode = nextFallback ? FailoverChatClient.MODE_AUTO_FAILOVER : FailoverChatClient.MODE_PRIMARY_ONLY;
        } else if (FailoverChatClient.MODE_PRIMARY_ONLY.equalsIgnoreCase(nextMode)) {
            nextFallback = false;
        } else if (FailoverChatClient.MODE_AUTO_FAILOVER.equalsIgnoreCase(nextMode)) {
            nextFallback = true;
        }

        try {
            moonshotClient.reconfigure(nextKimiUrl, nextKimiKey, nextKimiModel);
            if (claude != null) {
                claude.reconfigure(nextClaudeUrl, nextClaudeKey, nextClaudeModel);
            }
            List<FailoverChatClient.ManagedSlot> twoSlots = List.of(
                    createSlot("primary", nextKimiModel, nextKimiUrl, nextKimiModel, nextKimiKey, true),
                    createSlot("secondary", nextClaudeModel, nextClaudeUrl, nextClaudeModel, nextClaudeKey, true));
            failoverClient.configureModels(twoSlots, nextMode, twoSlots.get(0).id());
            failoverClient.setFallbackEnabled(nextFallback);
            failoverClient.setActiveMode(nextMode);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, ex.getMessage());
        }

        String actor = operator != null ? operator.getUsername() : "system";
        settings.upsert(KEY_MOONSHOT_BASE_URL, moonshotClient.baseUrl(), actor);
        settings.upsert(KEY_MOONSHOT_MODEL, moonshotClient.model(), actor);
        settings.upsert(KEY_MOONSHOT_API_KEY, nextKimiKey.isBlank() ? "" : encrypt(nextKimiKey), actor);
        settings.upsert(KEY_FALLBACK_ENABLED, String.valueOf(failoverClient.isFallbackEnabled()), actor);
        settings.upsert(KEY_ACTIVE_MODE, failoverClient.activeMode(), actor);
        settings.upsert(KEY_CLAUDE_BASE_URL, claude != null ? claude.baseUrl() : nextClaudeUrl, actor);
        settings.upsert(KEY_CLAUDE_MODEL, claude != null ? claude.model() : nextClaudeModel, actor);
        settings.upsert(KEY_CLAUDE_API_KEY, nextClaudeKey.isBlank() ? "" : encrypt(nextClaudeKey), actor);

        if (operator != null && operationLogService != null) {
            String summary = "mode=" + failoverClient.activeMode()
                    + ", primary=" + moonshotClient.model()
                    + "(key=" + (nextKimiKey.isBlank() ? "UNSET" : CredentialMasker.mask(nextKimiKey)) + ")"
                    + ", fallbackEnabled=" + failoverClient.isFallbackEnabled()
                    + ", secondary=" + nextClaudeModel
                    + "(key=" + (nextClaudeKey.isBlank() ? "UNSET" : CredentialMasker.mask(nextClaudeKey)) + ")";
            Map<String, Object> afterSummary = modelConfigSummary(
                    failoverClient.activeMode(), failoverClient.activeModelId(),
                    failoverClient.isFallbackEnabled(), failoverClient.orderedSlots());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("action", "UPDATE");
            detail.put("before", beforeSummary);
            detail.put("after", afterSummary);
            operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                    "PLANNING_MODEL_CONFIG_UPDATE", summary, "SUCCESS", null, detail);
        }
        return currentView();
    }

    private Map<String, Object> modelConfigSummary(String activeMode, String activeModelId,
                                                   boolean fallbackEnabled,
                                                   List<FailoverChatClient.ManagedSlot> slots) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("activeMode", activeMode);
        summary.put("activeModelId", activeModelId);
        summary.put("fallbackEnabled", fallbackEnabled);
        List<Map<String, Object>> modelSummaries = new ArrayList<>();
        if (slots != null) {
            for (FailoverChatClient.ManagedSlot s : slots) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", s.id());
                item.put("displayName", s.displayName());
                item.put("baseUrl", s.baseUrl());
                item.put("model", s.model());
                item.put("enabled", s.enabled());
                item.put("apiKey", (s.apiKey() == null || s.apiKey().isBlank()) ? "UNSET" : CredentialMasker.mask(s.apiKey()));
                modelSummaries.add(item);
            }
        }
        summary.put("models", modelSummaries);
        return summary;
    }

    public boolean hasLiveModelKey() {
        List<FailoverChatClient.ManagedSlot> slots = failoverClient.orderedSlots();
        String mode = failoverClient.activeMode();
        if (!slots.isEmpty()) {
            if (FailoverChatClient.MODE_SINGLE_MODEL.equals(mode)) {
                String activeId = failoverClient.activeModelId();
                return slots.stream()
                        .filter(s -> activeId.isBlank() ? s.enabled() : activeId.equals(s.id()))
                        .findFirst()
                        .map(s -> !s.apiKey().isBlank())
                        .orElse(false);
            }
            if (FailoverChatClient.MODE_PRIMARY_ONLY.equals(mode)) {
                return !slots.get(0).apiKey().isBlank();
            }
            if (FailoverChatClient.MODE_SECONDARY_ONLY.equals(mode)) {
                int idx = slots.size() > 1 ? 1 : 0;
                return !slots.get(idx).apiKey().isBlank();
            }
            return slots.stream().anyMatch(s -> s.enabled() && !s.apiKey().isBlank());
        }
        ClaudeChatClient claude = failoverClient.claudeSecondary();
        if (FailoverChatClient.MODE_SECONDARY_ONLY.equals(mode)) {
            return claude != null && !claude.apiKey().isBlank();
        }
        return !moonshotClient.apiKey().isBlank()
                || (failoverClient.isFallbackEnabled() && claude != null && !claude.apiKey().isBlank());
    }

    public GoalUnderstandingResponse delegateUnderstand(GoalUnderstandingRequest request) {
        return liveModelService.understand(request);
    }

    public PlanningResponse delegateGeneratePlan(PlanningRequest request) {
        return liveModelService.generatePlan(request);
    }

    private String findOrNull(String key) {
        return settings == null ? null : settings.findValue(key);
    }

    private static String blankOr(String candidate, String fallback) {
        return candidate == null || candidate.isBlank() ? fallback : candidate.trim();
    }

    private String encrypt(String plaintext) {
        try {
            return ENC_PREFIX + AeadCryptoHelper.encrypt(cipherKey, plaintext);
        } catch (Exception ex) {
            throw new IllegalStateException("无法加密模型密钥", ex);
        }
    }

    private String decryptIfPresent(String stored) {
        if (stored == null) return null;
        if (stored.isBlank()) return "";
        if (!stored.startsWith(ENC_PREFIX)) return stored.trim();
        try {
            return AeadCryptoHelper.decrypt(cipherKey, stored.substring(ENC_PREFIX.length()));
        } catch (Exception ex) {
            LOG.warn("Unable to decrypt stored planning model key (re-save model API key if migrated from legacy cipher format): {}",
                    ex.getMessage());
            return null;
        }
    }

    private static byte[] sha256(String value) {
        return AeadCryptoHelper.deriveKey(value);
    }

    public record PersistedModelEntry(
            String id,
            String displayName,
            String baseUrl,
            String model,
            String apiKey,
            Boolean enabled) {}

    public record ModelItemRequest(
            String id,
            String displayName,
            String baseUrl,
            String model,
            String apiKey,
            Boolean clearApiKey,
            Boolean enabled) {}

    public record UpdateRequest(
            String moonshotBaseUrl,
            String moonshotModel,
            String moonshotApiKey,
            Boolean clearMoonshotApiKey,
            Boolean fallbackEnabled,
            String activeMode,
            String activeModelId,
            List<ModelItemRequest> models,
            String claudeBaseUrl,
            String claudeModel,
            String claudeApiKey,
            Boolean clearClaudeApiKey) {

        /** Legacy 10-arg constructor. */
        public UpdateRequest(
                String moonshotBaseUrl,
                String moonshotModel,
                String moonshotApiKey,
                Boolean clearMoonshotApiKey,
                Boolean fallbackEnabled,
                String activeMode,
                String claudeBaseUrl,
                String claudeModel,
                String claudeApiKey,
                Boolean clearClaudeApiKey) {
            this(moonshotBaseUrl, moonshotModel, moonshotApiKey, clearMoonshotApiKey,
                    fallbackEnabled, activeMode, null, null, claudeBaseUrl, claudeModel, claudeApiKey, clearClaudeApiKey);
        }

        /** Legacy 9-arg constructor. */
        public UpdateRequest(
                String moonshotBaseUrl,
                String moonshotModel,
                String moonshotApiKey,
                Boolean clearMoonshotApiKey,
                Boolean fallbackEnabled,
                String claudeBaseUrl,
                String claudeModel,
                String claudeApiKey,
                Boolean clearClaudeApiKey) {
            this(moonshotBaseUrl, moonshotModel, moonshotApiKey, clearMoonshotApiKey,
                    fallbackEnabled, null, null, null, claudeBaseUrl, claudeModel, claudeApiKey, clearClaudeApiKey);
        }
    }
}
