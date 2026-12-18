package com.airport.ai.risk;

import com.airport.ai.auth.CurrentUser;
import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.ApiResponse;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 对应附录B 6.11节确定性高风险规则配置，仅配置管理员可操作（对应5.4.5业务规则5）。
 * 规则新增/修改均写入操作记录（对应5.7.2业务规则2"确定性高风险规则变更"）。
 */
@RestController
@RequestMapping("/api/v1/risk-rules")
@PreAuthorize("hasRole('CONFIG_ADMIN')")
public class RiskRuleController {

    static final int RULE_CODE_MAX = 64;      // risk_rules.rule_code VARCHAR(64)
    static final int RULE_VERSION_MAX = 16;   // risk_rules.rule_version VARCHAR(16)
    static final int RULE_CONTENT_MAX = 1000;
    /** 规则编号用作 /risk-rules/{ruleCode}/update 路径段，仅允许字母、数字、下划线和连字符。 */
    private static final Pattern RULE_CODE_PATTERN = Pattern.compile("[A-Za-z0-9_-]+");

    private final RiskRuleMapper riskRuleMapper;
    private final OperationLogService operationLogService;
    private final CurrentUser currentUser;
    private final RiskRuleVersionMapper riskRuleVersionMapper;

    public RiskRuleController(RiskRuleMapper riskRuleMapper, OperationLogService operationLogService, CurrentUser currentUser) {
        this(riskRuleMapper, operationLogService, currentUser, null);
    }

    @Autowired
    public RiskRuleController(RiskRuleMapper riskRuleMapper,
                              OperationLogService operationLogService,
                              CurrentUser currentUser,
                              RiskRuleVersionMapper riskRuleVersionMapper) {
        this.riskRuleMapper = riskRuleMapper;
        this.operationLogService = operationLogService;
        this.currentUser = currentUser;
        this.riskRuleVersionMapper = riskRuleVersionMapper;
    }

    @GetMapping
    public ApiResponse<List<RiskRule>> list(@RequestParam(required = false) Boolean enabled) {
        if (enabled != null) {
            return ApiResponse.ok(riskRuleMapper.findByEnabled(enabled));
        }
        return ApiResponse.ok(riskRuleMapper.findAll());
    }

    @GetMapping("/version")
    public ApiResponse<Map<String, String>> ruleSetVersion() {
        String version = currentRuleSetVersion();
        return ApiResponse.ok(Map.of("ruleSetVersion", version == null ? "V1.0" : version));
    }

    /**
     * 新增规则：编号与内容必填，缺失、空白或类型错误返回明确的参数错误且不写入任何记录（DEF-S3-041）；
     * 编号唯一（409）。新增规则改变生效规则集，规则集版本随之递增（见RiskRuleSetVersion）。
     */
    @PostMapping
    @Transactional
    public ApiResponse<RiskRule> create(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> input = body == null ? Map.of() : body;
        String ruleCode = requiredText(input.get("ruleCode"), "规则编号", RULE_CODE_MAX);
        if (!RULE_CODE_PATTERN.matcher(ruleCode).matches()) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "规则编号仅允许字母、数字、下划线和连字符");
        }
        String ruleContent = requiredText(input.get("ruleContent"), "规则内容", RULE_CONTENT_MAX);
        boolean enabled = input.containsKey("enabled") ? requiredBoolean(input.get("enabled")) : true;
        if (riskRuleMapper.existsByRuleCode(ruleCode)) {
            throw new BusinessException(ErrorCode.RISK_RULE_CODE_TAKEN, "规则编号已存在：" + ruleCode);
        }
        User operator = currentUser.get();
        RiskRule rule = new RiskRule();
        rule.setRuleCode(ruleCode);
        rule.setRuleContent(ruleContent);
        rule.setEnabled(enabled);
        rule.setDeleted(false);
        rule.setUpdatedBy(operator == null ? null : operator.getUsername());
        riskRuleMapper.insert(rule);
        recordVersionSnapshot(rule.getRuleCode(), rule.getRuleVersion(), rule.getRuleContent(),
                rule.getEnabled(), "CREATE", rule.getUpdatedBy());
        String ruleSetVer = bumpRuleSetVersion();

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("ruleCode", rule.getRuleCode());
        after.put("ruleContent", rule.getRuleContent());
        after.put("enabled", rule.getEnabled());
        after.put("ruleVersion", rule.getRuleVersion());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", "CREATE");
        detail.put("ruleContent", rule.getRuleContent());
        detail.put("enabled", rule.getEnabled());
        detail.put("ruleVersion", rule.getRuleVersion());
        detail.put("ruleSetVersion", ruleSetVer);
        detail.put("before", null);
        detail.put("after", after);
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "RISK_RULE_CHANGE", ruleCode, "SUCCESS", null, detail);
        return ApiResponse.ok(rule);
    }

    /**
     * 修改规则内容或启用状态（BL-013 / SRS V2.0.1）：
     * - 规则内容确有变更时生成新递增版本，写入历史快照并递增规则集版本；
     * - 仅启用/停用切换时不递增 rule_version 与规则集版本，仅更新状态并记录 before/after 审计日志；
     * - 先完整校验请求，任一字段非法时不修改规则对象、不升版本、不写库；均未实际变化时不写库。
     */
    @PostMapping("/{ruleCode}/update")
    @Transactional
    public ApiResponse<RiskRule> update(@PathVariable String ruleCode, @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> input = body == null ? Map.of() : body;
        String newContent = input.containsKey("ruleContent")
                ? requiredText(input.get("ruleContent"), "规则内容", RULE_CONTENT_MAX) : null;
        Boolean newEnabled = input.containsKey("enabled") ? requiredBoolean(input.get("enabled")) : null;
        if (newContent == null && newEnabled == null) {
            throw new BusinessException(ErrorCode.PARAM_MISSING, "请提供规则内容或启用状态");
        }
        RiskRule rule = riskRuleMapper.findByRuleCode(ruleCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.RISK_RULE_NOT_FOUND, "风险规则不存在：" + ruleCode));
        String beforeContent = rule.getRuleContent();
        Boolean beforeEnabled = rule.getEnabled();
        String beforeVersion = rule.getRuleVersion();
        boolean contentChanged = false;
        boolean enabledChanged = false;
        if (newContent != null && !newContent.equals(beforeContent)) {
            rule.setRuleContent(newContent);
            contentChanged = true;
        }
        if (newEnabled != null && !Objects.equals(beforeEnabled, newEnabled)) {
            rule.setEnabled(newEnabled);
            enabledChanged = true;
        }
        if (!contentChanged && !enabledChanged) {
            return ApiResponse.ok(rule);
        }
        User operator = currentUser.get();
        String operatorName = operator == null ? null : operator.getUsername();
        if (contentChanged) {
            rule.setRuleVersion(nextRuleVersion(ruleCode, rule.getRuleVersion()));
        }
        rule.setUpdatedAt(LocalDateTime.now());
        rule.setUpdatedBy(operatorName);
        riskRuleMapper.update(rule);

        String ruleSetVer;
        if (contentChanged) {
            recordVersionSnapshot(rule.getRuleCode(), rule.getRuleVersion(), rule.getRuleContent(),
                    rule.getEnabled(), "UPDATE", operatorName);
            ruleSetVer = bumpRuleSetVersion();
        } else {
            ruleSetVer = currentRuleSetVersion();
        }

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("ruleContent", beforeContent);
        before.put("enabled", beforeEnabled);
        before.put("ruleVersion", beforeVersion);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("ruleContent", rule.getRuleContent());
        after.put("enabled", rule.getEnabled());
        after.put("ruleVersion", rule.getRuleVersion());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", "UPDATE");
        detail.put("before", before);
        detail.put("after", after);
        detail.put("ruleSetVersion", ruleSetVer);
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "RISK_RULE_CHANGE", ruleCode, "SUCCESS", null, detail);
        return ApiResponse.ok(rule);
    }

    /**
     * 软删除非预置风险规则（BL-013 / SRS V2.0.1）：
     * - 禁止删除 3 条预置规则；
     * - 必须先停用（enabled == false）方可软删除；
     * - 置 deleted = TRUE，保留历史快照与审计记录，并递增全局规则集版本以防版本回退。
     */
    @DeleteMapping("/{ruleCode}")
    @Transactional
    public ApiResponse<Void> delete(@PathVariable String ruleCode) {
        RiskRule rule = riskRuleMapper.findByRuleCode(ruleCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.RISK_RULE_NOT_FOUND, "风险规则不存在：" + ruleCode));
        if (RiskRuleSetVersion.SEEDED_RULE_CODES.contains(ruleCode)) {
            throw new BusinessException(ErrorCode.PRESET_RISK_RULE_CANNOT_DELETE);
        }
        if (Boolean.TRUE.equals(rule.getEnabled())) {
            throw new BusinessException(ErrorCode.ENABLED_RISK_RULE_CANNOT_DELETE);
        }
        User operator = currentUser.get();
        String operatorName = operator == null ? null : operator.getUsername();
        LocalDateTime now = LocalDateTime.now();
        rule.setDeleted(true);
        rule.setDeletedAt(now);
        rule.setUpdatedAt(now);
        rule.setUpdatedBy(operatorName);
        riskRuleMapper.softDelete(ruleCode, operatorName, now);
        String ruleSetVer = bumpRuleSetVersion();

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("ruleCode", rule.getRuleCode());
        before.put("ruleContent", rule.getRuleContent());
        before.put("enabled", rule.getEnabled());
        before.put("ruleVersion", rule.getRuleVersion());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", "DELETE");
        detail.put("before", before);
        detail.put("after", null);
        detail.put("ruleSetVersion", ruleSetVer);
        operationLogService.record(operator == null ? null : operator.getId(),
                operator == null ? "SYSTEM" : operator.getUsername(),
                operator == null ? "CONFIG_ADMIN" : operator.getRole(),
                "RISK_RULE_CHANGE", ruleCode, "SUCCESS", null, detail);
        return ApiResponse.ok(null);
    }

    /** 查询指定规则的历史版本快照（按 id 倒序）。 */
    @GetMapping("/{ruleCode}/versions")
    public ApiResponse<List<RiskRuleVersion>> listVersions(@PathVariable String ruleCode) {
        riskRuleMapper.findByRuleCode(ruleCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.RISK_RULE_NOT_FOUND, "风险规则不存在：" + ruleCode));
        if (riskRuleVersionMapper == null) {
            return ApiResponse.ok(Collections.emptyList());
        }
        List<RiskRuleVersion> versions = riskRuleVersionMapper.findByRuleCodeOrderByIdDesc(ruleCode);
        return ApiResponse.ok(versions == null ? Collections.emptyList() : versions);
    }

    /**
     * 启用指定历史版本（通过重新启用历史版本实现回滚效果，BL-013 / SRS V2.0.1）。
     */
    @PostMapping("/{ruleCode}/versions/{versionId}/enable")
    @Transactional
    public ApiResponse<RiskRule> enableVersion(@PathVariable String ruleCode, @PathVariable Long versionId) {
        RiskRule rule = riskRuleMapper.findByRuleCode(ruleCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.RISK_RULE_NOT_FOUND, "风险规则不存在：" + ruleCode));
        RiskRuleVersion target = riskRuleVersionMapper == null ? null
                : riskRuleVersionMapper.findById(versionId).orElse(null);
        if (target == null || !ruleCode.equals(target.getRuleCode())) {
            throw new BusinessException(ErrorCode.RISK_RULE_VERSION_NOT_FOUND);
        }

        Map<String, Object> before = new LinkedHashMap<>();
        before.put("ruleContent", rule.getRuleContent());
        before.put("enabled", rule.getEnabled());
        before.put("ruleVersion", rule.getRuleVersion());

        User operator = currentUser.get();
        String operatorName = operator == null ? null : operator.getUsername();
        rule.setRuleContent(target.getRuleContent());
        rule.setRuleVersion(target.getRuleVersion());
        rule.setEnabled(true);
        rule.setUpdatedAt(LocalDateTime.now());
        rule.setUpdatedBy(operatorName);
        riskRuleMapper.update(rule);
        String ruleSetVer = bumpRuleSetVersion();

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("ruleContent", rule.getRuleContent());
        after.put("enabled", rule.getEnabled());
        after.put("ruleVersion", rule.getRuleVersion());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", "ENABLE_VERSION");
        detail.put("versionId", versionId);
        detail.put("targetVersion", target.getRuleVersion());
        detail.put("before", before);
        detail.put("after", after);
        detail.put("ruleSetVersion", ruleSetVer);
        operationLogService.record(operator == null ? null : operator.getId(),
                operator == null ? "SYSTEM" : operator.getUsername(),
                operator == null ? "CONFIG_ADMIN" : operator.getRole(),
                "RISK_RULE_CHANGE", ruleCode, "SUCCESS", null, detail);
        return ApiResponse.ok(rule);
    }

    /**
     * 规则版本回滚/恢复（保留兼容接口，推荐使用 /{ruleCode}/versions/{versionId}/enable）。
     * action: ROLLBACK，保留 before/after，记录 targetVersion 及回滚原因。
     */
    @PostMapping({"/{ruleCode}/rollback", "/{ruleCode}/restore"})
    @Transactional
    public ApiResponse<RiskRule> rollback(@PathVariable String ruleCode, @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> input = body == null ? Map.of() : body;
        String targetVersion = input.containsKey("targetVersion")
                ? requiredText(input.get("targetVersion"), "目标版本", RULE_VERSION_MAX)
                : (input.containsKey("ruleVersion") ? requiredText(input.get("ruleVersion"), "目标版本", RULE_VERSION_MAX) : null);
        if (targetVersion == null) {
            throw new BusinessException(ErrorCode.PARAM_MISSING, "请提供目标回滚版本号（targetVersion）");
        }
        RiskRule rule = riskRuleMapper.findByRuleCode(ruleCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.RISK_RULE_NOT_FOUND, "风险规则不存在：" + ruleCode));

        Map<String, Object> before = Map.of(
                "ruleContent", rule.getRuleContent(),
                "enabled", rule.getEnabled(),
                "ruleVersion", rule.getRuleVersion()
        );

        if (input.containsKey("ruleContent")) {
            rule.setRuleContent(requiredText(input.get("ruleContent"), "规则内容", RULE_CONTENT_MAX));
        }
        if (input.containsKey("enabled")) {
            rule.setEnabled(requiredBoolean(input.get("enabled")));
        }
        rule.setRuleVersion(targetVersion);
        rule.setUpdatedAt(java.time.LocalDateTime.now());
        User operator = currentUser.get();
        rule.setUpdatedBy(operator == null ? null : operator.getUsername());
        riskRuleMapper.update(rule);
        String ruleSetVer = bumpRuleSetVersion();

        Map<String, Object> after = Map.of(
                "ruleContent", rule.getRuleContent(),
                "enabled", rule.getEnabled(),
                "ruleVersion", rule.getRuleVersion()
        );
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", "ROLLBACK");
        detail.put("before", before);
        detail.put("after", after);
        detail.put("targetVersion", targetVersion);
        detail.put("reason", input.getOrDefault("reason", "安全回滚恢复至原始可审计基线版本"));
        detail.put("ruleSetVersion", ruleSetVer);
        operationLogService.record(operator == null ? null : operator.getId(),
                operator == null ? "SYSTEM" : operator.getUsername(),
                operator == null ? "CONFIG_ADMIN" : operator.getRole(),
                "RISK_RULE_CHANGE", ruleCode, "SUCCESS", null, detail);

        return ApiResponse.ok(rule);
    }

    private void recordVersionSnapshot(String ruleCode, String ruleVersion, String ruleContent,
                                       Boolean enabled, String changeType, String operator) {
        if (riskRuleVersionMapper == null) return;
        RiskRuleVersion snapshot = new RiskRuleVersion();
        snapshot.setRuleCode(ruleCode);
        snapshot.setRuleVersion(ruleVersion);
        snapshot.setRuleContent(ruleContent);
        snapshot.setEnabled(enabled);
        snapshot.setChangeType(changeType);
        snapshot.setOperator(operator == null ? "SYSTEM" : operator);
        snapshot.setCreatedAt(LocalDateTime.now());
        riskRuleVersionMapper.insert(snapshot);
    }

    private String currentRuleSetVersion() {
        if (riskRuleVersionMapper != null) {
            String metaVersion = riskRuleVersionMapper.findCurrentRuleSetVersion();
            if (metaVersion != null && !metaVersion.isBlank()) {
                return metaVersion;
            }
        }
        List<RiskRule> all = riskRuleMapper.findAll();
        return all == null ? null : RiskRuleSetVersion.of(all);
    }

    private String bumpRuleSetVersion() {
        if (riskRuleVersionMapper != null) {
            riskRuleVersionMapper.incrementRuleSetVersion();
        }
        return currentRuleSetVersion();
    }

    private String nextRuleVersion(String ruleCode, String current) {
        BigDecimal max = parseVersionNumber(current);
        if (riskRuleVersionMapper != null) {
            List<RiskRuleVersion> history = riskRuleVersionMapper.findByRuleCodeOrderByIdDesc(ruleCode);
            if (history != null) {
                for (RiskRuleVersion v : history) {
                    BigDecimal parsed = parseVersionNumber(v.getRuleVersion());
                    if (parsed != null && (max == null || parsed.compareTo(max) > 0)) {
                        max = parsed;
                    }
                }
            }
        }
        if (max == null) {
            return bumpVersion(current);
        }
        return "V" + max.add(new BigDecimal("0.1")).stripTrailingZeros().toPlainString();
    }

    private static BigDecimal parseVersionNumber(String version) {
        if (version == null || version.isBlank()) return null;
        try {
            return new BigDecimal(version.replace("V", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String requiredText(Object value, String label, int maxLength) {
        if (value == null || (value instanceof String s && s.isBlank())) {
            throw new BusinessException(ErrorCode.PARAM_MISSING, label + "不能为空");
        }
        if (!(value instanceof String text)) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, label + "应为文本");
        }
        String trimmed = text.trim();
        if (trimmed.length() > maxLength) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, label + "不得超过" + maxLength + "个字符");
        }
        return com.airport.ai.common.XssSanitizer.sanitizeRichText(trimmed);
    }

    static boolean requiredBoolean(Object value) {
        if (value instanceof Boolean b) return b;
        if (value instanceof String s && ("true".equals(s) || "false".equals(s))) return Boolean.parseBoolean(s);
        throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "启用状态应为true或false");
    }

    /**
     * double加法在多次修改后会产生浮点误差（如1.1+0.1=1.2000000000000002），超出
     * rule_version varchar(16)导致写库失败，改用BigDecimal精确计算，这是此前从未
     * 被触发过的既有缺陷（此前从未有人对同一规则连续修改验证过版本号递增）。
     */
    private String bumpVersion(String current) {
        try {
            String numPart = current.replace("V", "");
            java.math.BigDecimal v = new java.math.BigDecimal(numPart);
            return "V" + v.add(new java.math.BigDecimal("0.1")).stripTrailingZeros().toPlainString();
        } catch (NumberFormatException e) {
            return "V1.1";
        }
    }
}
