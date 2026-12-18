package com.airport.ai.risk;

import com.airport.ai.auth.CurrentUser;
import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * BL-013 / SRS V2.0.1（JSAICCSKCX-155）：
 * - 规则启停不递增 rule_version 与全局规则集版本，仍写 before/after 审计日志；
 * - 规则内容变更递增版本、写历史快照并递增全局规则集版本；
 * - 非预置规则须先停用方可软删除，预置规则禁删；
 * - 启用历史版本实现回滚效果，且全局规则集版本单调递增不回退。
 */
class RiskRuleVersioningTest {

    private final RiskRuleMapper mapper = mock(RiskRuleMapper.class);
    private final RiskRuleVersionMapper versionMapper = mock(RiskRuleVersionMapper.class);
    private final OperationLogService audit = mock(OperationLogService.class);
    private final CurrentUser currentUser = mock(CurrentUser.class);
    private final AtomicInteger metaSeq = new AtomicInteger(0);
    private final RiskRuleController controller =
            new RiskRuleController(mapper, audit, currentUser, versionMapper);

    RiskRuleVersioningTest() {
        when(versionMapper.findCurrentRuleSetVersion()).thenAnswer(inv -> "V1." + metaSeq.get());
        when(versionMapper.incrementRuleSetVersion()).thenAnswer(inv -> {
            metaSeq.incrementAndGet();
            return 1;
        });
    }

    private RiskRule rule(String code, String version, boolean enabled) {
        RiskRule r = new RiskRule();
        r.setId(1L);
        r.setRuleCode(code);
        r.setRuleContent("content");
        r.setRuleVersion(version);
        r.setEnabled(enabled);
        r.setDeleted(false);
        when(mapper.findByRuleCode(code)).thenReturn(Optional.of(r));
        User u = new User();
        u.setId(1L);
        u.setUsername("cfg");
        u.setRole("CONFIG_ADMIN");
        when(currentUser.get()).thenReturn(u);
        return r;
    }

    private RiskRule rule(String version, boolean enabled) {
        return rule("RULE_CROSS_ZONE", version, enabled);
    }

    private Map<String, Object> body(String k, Object v) {
        Map<String, Object> m = new HashMap<>();
        m.put(k, v);
        return m;
    }

    @Test
    void disablingDoesNotBumpVersionOrRuleSetVersion() {
        RiskRule r = rule("V1.1", true);
        controller.update("RULE_CROSS_ZONE", body("enabled", false));
        assertEquals("V1.1", r.getRuleVersion());
        assertFalse(r.getEnabled());
        assertEquals(0, metaSeq.get());
        verify(versionMapper, never()).insert(any());
        verify(versionMapper, never()).incrementRuleSetVersion();
        verify(mapper).update(r);
        verify(audit).record(eq(1L), eq("cfg"), eq("CONFIG_ADMIN"), eq("RISK_RULE_CHANGE"),
                eq("RULE_CROSS_ZONE"), eq("SUCCESS"), isNull(), any());
    }

    @Test
    void enablingDoesNotBumpVersionOrRuleSetVersion() {
        RiskRule r = rule("V1.2", false);
        controller.update("RULE_CROSS_ZONE", body("enabled", true));
        assertEquals("V1.2", r.getRuleVersion());
        assertTrue(r.getEnabled());
        assertEquals(0, metaSeq.get());
        verify(versionMapper, never()).insert(any());
        verify(versionMapper, never()).incrementRuleSetVersion();
    }

    @Test
    void contentChangeBumpsVersionWritesSnapshotAndIncrementsRuleSetVersion() {
        RiskRule r = rule("V1.0", true);
        Map<String, Object> b = body("ruleContent", "new");
        b.put("enabled", false);
        controller.update("RULE_CROSS_ZONE", b);
        assertEquals("V1.1", r.getRuleVersion());
        assertFalse(r.getEnabled());
        assertEquals("V1.1", controller.ruleSetVersion().getData().get("ruleSetVersion"));
        verify(versionMapper).insert(argThat(v ->
                "RULE_CROSS_ZONE".equals(v.getRuleCode())
                        && "V1.1".equals(v.getRuleVersion())
                        && "new".equals(v.getRuleContent())
                        && "UPDATE".equals(v.getChangeType())));
    }

    @Test
    void unchangedEnabledFlagDoesNotBumpOrUpdate() {
        RiskRule r = rule("V1.0", true);
        controller.update("RULE_CROSS_ZONE", body("enabled", true));
        assertEquals("V1.0", r.getRuleVersion());
        verify(mapper, never()).update(any());
    }

    @Test
    void createRecordsInitialSnapshotAndIncrementsRuleSetVersion() {
        User u = new User();
        u.setId(1L);
        u.setUsername("cfg");
        u.setRole("CONFIG_ADMIN");
        when(currentUser.get()).thenReturn(u);
        when(mapper.existsByRuleCode("RULE_CUSTOM_1")).thenReturn(false);

        controller.create(Map.of("ruleCode", "RULE_CUSTOM_1", "ruleContent", "自定义规则", "enabled", true));
        assertEquals(1, metaSeq.get());
        verify(versionMapper).insert(argThat(v ->
                "RULE_CUSTOM_1".equals(v.getRuleCode())
                        && "V1.0".equals(v.getRuleVersion())
                        && "CREATE".equals(v.getChangeType())));
    }

    @Test
    void deleteRejectsPresetAndEnabledRules() {
        rule("RULE_CROSS_ZONE", "V1.0", false);
        BusinessException presetEx = assertThrows(BusinessException.class, () -> controller.delete("RULE_CROSS_ZONE"));
        assertEquals(ErrorCode.PRESET_RISK_RULE_CANNOT_DELETE, presetEx.getErrorCode());

        rule("RULE_CUSTOM_ON", "V1.0", true);
        BusinessException enabledEx = assertThrows(BusinessException.class, () -> controller.delete("RULE_CUSTOM_ON"));
        assertEquals(ErrorCode.ENABLED_RISK_RULE_CANNOT_DELETE, enabledEx.getErrorCode());
        verify(mapper, never()).softDelete(any(), any(), any());
    }

    @Test
    void deleteSoftDeletesDisabledCustomRuleWithoutRegressingRuleSetVersion() {
        metaSeq.set(3);
        rule("RULE_CUSTOM_OFF", "V1.1", false);
        controller.delete("RULE_CUSTOM_OFF");
        verify(mapper).softDelete(eq("RULE_CUSTOM_OFF"), eq("cfg"), any());
        assertEquals(4, metaSeq.get());
        assertEquals("V1.4", controller.ruleSetVersion().getData().get("ruleSetVersion"));
    }

    @Test
    void enableHistoricalVersionRestoresContentVersionAndEnablesRule() {
        metaSeq.set(2);
        RiskRule r = rule("RULE_CUSTOM_H", "V1.2", false);
        r.setRuleContent("newest content");

        RiskRuleVersion v10 = new RiskRuleVersion();
        v10.setId(100L);
        v10.setRuleCode("RULE_CUSTOM_H");
        v10.setRuleVersion("V1.0");
        v10.setRuleContent("initial content");
        when(versionMapper.findById(100L)).thenReturn(Optional.of(v10));

        controller.enableVersion("RULE_CUSTOM_H", 100L);
        assertEquals("V1.0", r.getRuleVersion());
        assertEquals("initial content", r.getRuleContent());
        assertTrue(r.getEnabled());
        assertEquals(3, metaSeq.get());
        verify(mapper).update(r);

        // 回滚后再编辑内容，应基于历史最大版本递增而非撞上 V1.1
        RiskRuleVersion v12 = new RiskRuleVersion();
        v12.setId(102L);
        v12.setRuleCode("RULE_CUSTOM_H");
        v12.setRuleVersion("V1.2");
        when(versionMapper.findByRuleCodeOrderByIdDesc("RULE_CUSTOM_H")).thenReturn(List.of(v12, v10));

        controller.update("RULE_CUSTOM_H", Map.of("ruleContent", "after rollback edit"));
        assertEquals("V1.3", r.getRuleVersion());
        assertEquals(4, metaSeq.get());
    }

    @Test
    void enableVersionRejectsMissingOrMismatchedRuleCode() {
        rule("RULE_A", "V1.1", true);
        RiskRuleVersion other = new RiskRuleVersion();
        other.setId(200L);
        other.setRuleCode("RULE_B");
        when(versionMapper.findById(200L)).thenReturn(Optional.of(other));
        when(versionMapper.findById(999L)).thenReturn(Optional.empty());

        assertEquals(ErrorCode.RISK_RULE_VERSION_NOT_FOUND,
                assertThrows(BusinessException.class, () -> controller.enableVersion("RULE_A", 200L)).getErrorCode());
        assertEquals(ErrorCode.RISK_RULE_VERSION_NOT_FOUND,
                assertThrows(BusinessException.class, () -> controller.enableVersion("RULE_A", 999L)).getErrorCode());
    }

    @Test
    void rollbackRejectsVersionLongerThan16Chars() {
        rule("V1.0", true);
        Map<String, Object> body = Map.of("targetVersion", "V1234567890123456"); // 17 chars
        BusinessException ex = assertThrows(BusinessException.class, () -> controller.rollback("RULE_CROSS_ZONE", body));
        assertEquals(ErrorCode.PARAM_FORMAT_ERROR, ex.getErrorCode());
    }

    @Test
    void ruleSetVersionFallbackChangesWithEveryRuleChange() {
        RiskRule a = rule("V1.0", true);
        RiskRule b = new RiskRule();
        b.setRuleVersion("V1.0");
        assertEquals("V1.0", RiskRuleSetVersion.of(List.of(a, b)));
        a.setRuleVersion("V1.1");
        assertEquals("V1.1", RiskRuleSetVersion.of(List.of(a, b)));
        b.setRuleVersion("V1.2");
        assertEquals("V1.3", RiskRuleSetVersion.of(List.of(a, b)));
    }

    @Test
    void assessmentPrefersMetaRuleSetVersionWhenPresent() {
        RiskRule on = new RiskRule();
        on.setRuleCode("RULE_RESOURCE_CRITICAL");
        on.setRuleVersion("V1.0");
        on.setEnabled(true);
        RiskRuleMapper m = mock(RiskRuleMapper.class);
        when(m.findAll()).thenReturn(List.of(on));
        when(m.findByEnabled(true)).thenReturn(List.of(on));
        RiskRuleVersionMapper vm = mock(RiskRuleVersionMapper.class);
        when(vm.findCurrentRuleSetVersion()).thenReturn("V1.9");

        RiskAssessmentService service = new RiskAssessmentService(m, 0.8, 60, 1);
        ReflectionTestUtils.setField(service, "riskRuleVersionMapper", vm);

        com.airport.ai.task.PlanVersion plan = new com.airport.ai.task.PlanVersion();
        plan.setStructureCheckResult("PASS");
        plan.setCapabilityCheckResult("PASS");
        plan.setConstraintCheckResult("PASS");
        plan.setPlanSteps("[{\"stepSeq\":1,\"capabilityType\":\"CAP_NAVIGATION\"}]");

        RiskAssessmentResult result = service.assess(plan, "GENERAL_GUIDANCE", java.time.LocalDateTime.now(), false, 1);
        assertEquals("V1.9", result.getRuleSetVersion());
    }

    @Test
    void rollbackRestoresTargetVersionAndEnabledState() {
        RiskRule r = rule("V15.2", true);
        Map<String, Object> body = new HashMap<>();
        body.put("targetVersion", "V15");
        body.put("enabled", true);
        body.put("reason", "安全回滚恢复至原始可审计基线版本");
        controller.rollback("RULE_CROSS_ZONE", body);
        assertEquals("V15", r.getRuleVersion());
        assertTrue(r.getEnabled());
        assertEquals(1, metaSeq.get());
        verify(mapper).update(r);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(audit).record(eq(1L), eq("cfg"), eq("CONFIG_ADMIN"), eq("RISK_RULE_CHANGE"),
                eq("RULE_CROSS_ZONE"), eq("SUCCESS"), isNull(), captor.capture());
        assertEquals("V1.1", captor.getValue().get("ruleSetVersion"));
    }
}
