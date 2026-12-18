package com.airport.ai.baseline;

import com.airport.ai.auth.OperationLogService;
import com.airport.ai.auth.User;
import com.airport.ai.baseline.dto.DryRunRequest;
import com.airport.ai.common.ApiResponse;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.common.GlobalExceptionHandler;
import com.airport.ai.device.DeviceAgentMapper;
import com.airport.ai.device.DeviceCapabilityMapper;
import com.airport.ai.event.TaskEventService;
import com.airport.ai.task.PlanVersionMapper;
import com.airport.ai.task.TaskCodeGenerator;
import com.airport.ai.task.TaskMapper;
import com.airport.ai.taskdef.TaskDefinitionService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Round 8 专项测试：JSAICCSKCX-157（非草稿模板禁止试运行）与 JSAICCSKCX-158（模板删除前置校验与外键异常区分）。
 */
class BaselineTemplateRound8Test {

    private final BaselineTemplateMapper templateMapper = mock(BaselineTemplateMapper.class);
    private final DeviceCapabilityMapper capabilityMapper = mock(DeviceCapabilityMapper.class);
    private final OperationLogService auditService = mock(OperationLogService.class);
    private final TaskDefinitionService taskDefinitionService = mock(TaskDefinitionService.class);
    private final PlanVersionMapper planVersionMapper = mock(PlanVersionMapper.class);

    private User operator() {
        User u = new User();
        u.setId(10L);
        u.setUsername("cfg-admin");
        u.setRole("CONFIG_ADMIN");
        return u;
    }

    private BaselineDryRunService dryRunService() {
        return new BaselineDryRunService(
                templateMapper,
                mock(TaskMapper.class),
                planVersionMapper,
                mock(TaskEventService.class),
                mock(DeviceAgentMapper.class),
                capabilityMapper,
                mock(DryRunDeviceSelectionMapper.class),
                auditService,
                mock(TaskCodeGenerator.class)
        );
    }

    @Test
    void nonDraftTemplatesAreRejectedFromDryRunWith400() {
        BaselineDryRunService service = dryRunService();
        DryRunRequest req = new DryRunRequest();
        req.setInputParams(Map.of());
        req.setSimulatedDevices(List.of());

        for (String status : List.of("DRY_RUN_PASSED", "ENABLED", "DISABLED")) {
            BaselineTemplate tpl = new BaselineTemplate();
            tpl.setId(1L);
            tpl.setTemplateName("tpl-" + status);
            tpl.setTemplateStatus(status);
            tpl.setSteps("[]");
            when(templateMapper.findById(1L)).thenReturn(Optional.of(tpl));

            BusinessException ex = assertThrows(BusinessException.class, () -> service.dryRun(1L, req, operator()));
            assertEquals(ErrorCode.TEMPLATE_NOT_DRAFT, ex.getErrorCode(), "状态 " + status + " 应返回 TEMPLATE_NOT_DRAFT");
            assertEquals(HttpStatus.BAD_REQUEST, ex.getErrorCode().getHttpStatus());
        }
    }

    @Test
    void draftTemplatePassesStatusWhitelistCheck() {
        BaselineDryRunService service = dryRunService();
        BaselineTemplate tpl = new BaselineTemplate();
        tpl.setId(2L);
        tpl.setTemplateName("tpl-draft");
        tpl.setTemplateStatus("DRAFT");
        tpl.setSteps("[]"); // 通过 DRAFT 状态检查后将在步骤数校验失败
        when(templateMapper.findById(2L)).thenReturn(Optional.of(tpl));

        DryRunRequest req = new DryRunRequest();
        req.setInputParams(Map.of());
        req.setSimulatedDevices(List.of());

        BusinessException ex = assertThrows(BusinessException.class, () -> service.dryRun(2L, req, operator()));
        assertEquals(ErrorCode.DRY_RUN_DEVICE_MISMATCH, ex.getErrorCode());
    }

    @Test
    void deleteRejectsEnabledTemplate() {
        BaselineTemplateService service = new BaselineTemplateService(
                templateMapper, capabilityMapper, auditService, taskDefinitionService, planVersionMapper);
        BaselineTemplate tpl = new BaselineTemplate();
        tpl.setId(3L);
        tpl.setTemplateName("tpl-enabled");
        tpl.setIsPreset(false);
        tpl.setTemplateStatus("ENABLED");
        when(templateMapper.findById(3L)).thenReturn(Optional.of(tpl));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.delete(3L, operator()));
        assertEquals(ErrorCode.ENABLED_TEMPLATE_CANNOT_DELETE, ex.getErrorCode());
        assertEquals(HttpStatus.BAD_REQUEST, ex.getErrorCode().getHttpStatus());
        verify(templateMapper, never()).deleteById(any());
    }

    @Test
    void deleteRejectsTemplateReferencedByPlanVersionsWith409() {
        BaselineTemplateService service = new BaselineTemplateService(
                templateMapper, capabilityMapper, auditService, taskDefinitionService, planVersionMapper);
        BaselineTemplate tpl = new BaselineTemplate();
        tpl.setId(4L);
        tpl.setTemplateName("tpl-referenced");
        tpl.setIsPreset(false);
        tpl.setTemplateStatus("DRY_RUN_PASSED");
        when(templateMapper.findById(4L)).thenReturn(Optional.of(tpl));
        when(planVersionMapper.countByBaselineTemplateId(4L)).thenReturn(2L);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.delete(4L, operator()));
        assertEquals(ErrorCode.TEMPLATE_IN_USE, ex.getErrorCode());
        assertEquals(HttpStatus.CONFLICT, ex.getErrorCode().getHttpStatus());
        assertTrue(ex.getMessage().contains("停用"));
        verify(templateMapper, never()).deleteById(any());
    }

    @Test
    void deleteAllowsUnusedNonPresetDraftOrDisabledTemplate() {
        BaselineTemplateService service = new BaselineTemplateService(
                templateMapper, capabilityMapper, auditService, taskDefinitionService, planVersionMapper);
        BaselineTemplate tpl = new BaselineTemplate();
        tpl.setId(5L);
        tpl.setTemplateName("tpl-unused");
        tpl.setIsPreset(false);
        tpl.setTemplateStatus("DRAFT");
        tpl.setSteps("[]");
        when(templateMapper.findById(5L)).thenReturn(Optional.of(tpl));
        when(planVersionMapper.countByBaselineTemplateId(5L)).thenReturn(0L);

        service.delete(5L, operator());
        verify(templateMapper).deleteById(5L);
    }

    @Test
    void globalExceptionHandlerDistinguishesForeignKeyFromUniqueViolation() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(auditService);

        SQLException fkSqlEx = new SQLException("update or delete violates foreign key constraint", "23503");
        DataIntegrityViolationException fkEx = new DataIntegrityViolationException("fk", fkSqlEx);
        ResponseEntity<ApiResponse<Void>> fkResp = handler.handleDataIntegrityViolation(
                fkEx, new MockHttpServletRequest("DELETE", "/api/v1/baseline-templates/4"));
        assertEquals(HttpStatus.CONFLICT, fkResp.getStatusCode());
        assertEquals(ErrorCode.FOREIGN_KEY_CONSTRAINT_VIOLATION.getCode(), fkResp.getBody().getCode());
        assertTrue(fkResp.getBody().getMessage().contains("关联引用"));

        SQLException ukSqlEx = new SQLException("duplicate key value violates unique constraint", "23505");
        DataIntegrityViolationException ukEx = new DataIntegrityViolationException("uk", ukSqlEx);
        ResponseEntity<ApiResponse<Void>> ukResp = handler.handleDataIntegrityViolation(
                ukEx, new MockHttpServletRequest("POST", "/api/v1/baseline-templates"));
        assertEquals(HttpStatus.CONFLICT, ukResp.getStatusCode());
        assertEquals(ErrorCode.DUPLICATE_KEY_CONFLICT.getCode(), ukResp.getBody().getCode());

        DuplicateKeyException userUkEx = new DuplicateKeyException(
                "duplicate key value violates unique constraint \"uq_users_username_active_lower_trim\"");
        ResponseEntity<ApiResponse<Void>> userResp = handler.handleDataIntegrityViolation(
                userUkEx, new MockHttpServletRequest("POST", "/api/v1/users"));
        assertEquals(HttpStatus.CONFLICT, userResp.getStatusCode());
        assertEquals(ErrorCode.USERNAME_TAKEN.getCode(), userResp.getBody().getCode());
    }
}
