package com.airport.ai.auth;

import com.airport.ai.auth.dto.CreateUserRequest;
import com.airport.ai.auth.dto.LoginRequest;
import com.airport.ai.auth.dto.LoginResponse;
import com.airport.ai.auth.dto.UpdateUserRequest;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.common.GlobalExceptionHandler;
import com.airport.ai.event.OperationLog;
import com.airport.ai.event.OperationLogMapper;
import com.airport.ai.testsupport.TestSecurityFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Round 7 (JSAICCSKCX-146/147/148/149/150) 账号管理与认证安全专项单元测试。
 */
class UserManagementRound7Test {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private UserMapper userMapper;
    private PasswordEncoder encoder;
    private OperationLogMapper logMapper;
    private SessionService sessionService;
    private OperationLogService auditService;
    private UserService userService;
    private AuthService authService;
    private User admin;

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        encoder = mock(PasswordEncoder.class);
        logMapper = mock(OperationLogMapper.class);
        sessionService = mock(SessionService.class);
        auditService = new OperationLogService(logMapper);
        userService = new UserService(userMapper, encoder, auditService, sessionService);
        authService = new AuthService(userMapper, encoder, sessionService, auditService, 3);

        when(encoder.encode(any())).thenReturn("ENCODED-HASH");
        when(sessionService.createSession(anyLong())).thenReturn(TestSecurityFixtures.randomToken("sess"));
        when(sessionService.getIdleTimeoutSeconds()).thenReturn(1800L);

        admin = buildUser(1L, "admin", "SYSTEM_ADMIN", "ACTIVE");
    }

    private User buildUser(Long id, String username, String role, String status) {
        User u = new User();
        u.setId(id);
        u.setUsername(username);
        u.setRealName("测试用户");
        u.setRole(role);
        u.setContact("13800138000");
        u.setStatus(status);
        u.setPasswordHash("STORED-HASH");
        u.setFailedLoginAttempts(0);
        return u;
    }

    private CreateUserRequest buildCreateReq(String username, String contact) {
        CreateUserRequest req = new CreateUserRequest();
        req.setUsername(username);
        String secret = TestSecurityFixtures.randomStrongSecret();
        req.setPassword(secret);
        req.setRealName("张三");
        req.setRole("OPERATOR");
        req.setContact(contact);
        return req;
    }

    // --- JSAICCSKCX-148: 用户名归一化与唯一性 ---

    @Test
    void createAndLoginNormalizeUsernameTrimAndLowercase() {
        when(userMapper.existsByUsername("op_alpha")).thenReturn(false);
        CreateUserRequest createReq = buildCreateReq("  Op_Alpha \t", "13912345678");
        assertEquals("op_alpha", createReq.getUsername());

        User created = userService.create(createReq, admin);
        assertEquals("op_alpha", created.getUsername());
        verify(userMapper).existsByUsername("op_alpha");

        created.setId(12L);
        when(userMapper.findByUsername("op_alpha")).thenReturn(Optional.of(created));
        when(encoder.matches(any(), any())).thenReturn(true);

        LoginRequest loginReq = new LoginRequest();
        loginReq.setUsername("  OP_ALPHA  ");
        String secret = TestSecurityFixtures.randomStrongSecret();
        loginReq.setPassword(secret);

        LoginResponse resp = authService.login(loginReq, TestSecurityFixtures.testIp(198, 51, 100, 1));
        assertEquals("op_alpha", resp.getUser().getUsername());
        verify(userMapper).findByUsername("op_alpha");
    }

    @Test
    void createConcurrentUsernameUniqueViolationMapsTo4002() {
        when(userMapper.existsByUsername("dup_user")).thenReturn(false);
        when(userMapper.insert(any(User.class))).thenThrow(
                new DuplicateKeyException("ERROR: duplicate key value violates unique constraint \"uq_users_username_active_lower_trim\""));

        CreateUserRequest req = buildCreateReq("Dup_User", "13800138001");
        BusinessException ex = assertThrows(BusinessException.class, () -> userService.create(req, admin));
        assertEquals(ErrorCode.USERNAME_TAKEN, ex.getErrorCode());

        GlobalExceptionHandler handler = new GlobalExceptionHandler(auditService);
        MockHttpServletRequest httpReq = new MockHttpServletRequest("POST", "/api/v1/users");
        var response = handler.handleDataIntegrityViolation(
                new DuplicateKeyException("violates unique constraint uq_users_username_active_lower_trim"), httpReq);
        assertEquals(409, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(ErrorCode.USERNAME_TAKEN.getCode(), response.getBody().getCode());
    }

    @Test
    void migrationAndMapperEnforcePartialUniqueIndexAndSoftDeleteFilter() throws Exception {
        String sql = Files.readString(
                Path.of("src/main/resources/db/migration/V55__user_username_normalization_and_soft_delete.sql"),
                StandardCharsets.UTF_8);
        assertTrue(sql.contains("DELETED"));
        assertTrue(sql.contains("users_username_key"));
        assertTrue(sql.contains("uq_users_username_active_lower_trim"));
        assertTrue(sql.contains("WHERE status <> 'DELETED'"));

        String xml = Files.readString(Path.of("src/main/resources/mapper/UserMapper.xml"), StandardCharsets.UTF_8);
        assertTrue(xml.contains("LOWER(TRIM(username)) = LOWER(TRIM(#{username}))"));
        assertTrue(xml.contains("status &lt;&gt; 'DELETED'"));
    }

    // --- JSAICCSKCX-150: 重置密码清零失败次数且不自动解锁 ---

    @Test
    void resetPasswordClearsFailedAttemptsWithoutUnlocking() {
        User locked = buildUser(20L, "locked_op", "OPERATOR", "LOCKED");
        locked.setFailedLoginAttempts(3);
        locked.setLastFailedLoginAt(LocalDateTime.now().minusMinutes(5));
        when(userMapper.findById(20L)).thenReturn(Optional.of(locked));

        String nextSecret = TestSecurityFixtures.randomStrongSecret();
        userService.resetPassword(20L, nextSecret, admin);

        assertEquals(0, locked.getFailedLoginAttempts());
        assertNull(locked.getLastFailedLoginAt());
        assertEquals("LOCKED", locked.getStatus(), "重置密码严禁自动解除 LOCKED 状态");
        verify(sessionService).invalidateUserSessions(20L);
    }

    // --- JSAICCSKCX-147: 编辑与软删除 ---

    @Test
    void updateUserSanitizesFieldsInvalidatesSessionOnRoleChangeAndAudits() throws Exception {
        User target = buildUser(30L, "op30", "OPERATOR", "ACTIVE");
        when(userMapper.findById(30L)).thenReturn(Optional.of(target));

        UpdateUserRequest req = new UpdateUserRequest();
        req.setRealName("  李四<script>x</script>  ");
        req.setRole("CONFIG_ADMIN");
        req.setContact("13700137000");

        User updated = userService.update(30L, req, admin);
        assertEquals("op30", updated.getUsername());
        assertFalse(updated.getRealName().contains("<script>"));
        assertEquals("CONFIG_ADMIN", updated.getRole());
        assertEquals("13700137000", updated.getContact());
        verify(sessionService).invalidateUserSessions(30L);

        ArgumentCaptor<OperationLog> captor = ArgumentCaptor.forClass(OperationLog.class);
        verify(logMapper).insert(captor.capture());
        assertEquals("USER_UPDATE", captor.getValue().getOperationType());
        JsonNode detail = MAPPER.readTree(captor.getValue().getDetail());
        assertEquals("OPERATOR", detail.get("before").get("role").asText());
        assertEquals("CONFIG_ADMIN", detail.get("after").get("role").asText());
        assertTrue(detail.get("roleChanged").asBoolean());
        assertFalse(captor.getValue().getDetail().contains("13700137000"));
    }

    @Test
    void updateUserGuardsSelfRoleAndLastSystemAdmin() {
        when(userMapper.findById(1L)).thenReturn(Optional.of(admin));
        UpdateUserRequest demoteSelf = new UpdateUserRequest();
        demoteSelf.setRealName("管理员");
        demoteSelf.setRole("OPERATOR");
        demoteSelf.setContact("13800138000");
        BusinessException selfEx = assertThrows(BusinessException.class, () -> userService.update(1L, demoteSelf, admin));
        assertEquals(ErrorCode.CANNOT_MODIFY_SELF_ROLE, selfEx.getErrorCode());

        User otherAdmin = buildUser(2L, "admin2", "SYSTEM_ADMIN", "ACTIVE");
        when(userMapper.findById(2L)).thenReturn(Optional.of(otherAdmin));
        when(userMapper.countActiveByRole("SYSTEM_ADMIN")).thenReturn(1);
        BusinessException lastEx = assertThrows(BusinessException.class, () -> userService.update(2L, demoteSelf, admin));
        assertEquals(ErrorCode.LAST_SYSTEM_ADMIN, lastEx.getErrorCode());

        // 同角色修改姓名/联系方式不应失效会话
        UpdateUserRequest sameRole = new UpdateUserRequest();
        sameRole.setRealName("管理员二");
        sameRole.setRole("SYSTEM_ADMIN");
        sameRole.setContact("13800138002");
        userService.update(2L, sameRole, admin);
        verify(sessionService, never()).invalidateUserSessions(2L);
    }

    @Test
    void deleteUserSoftDeletesAndGuardsSelfPresetAndLastAdmin() throws Exception {
        BusinessException selfEx = assertThrows(BusinessException.class, () -> userService.delete(1L, admin));
        assertEquals(ErrorCode.CANNOT_DELETE_SELF, selfEx.getErrorCode());

        User admin2 = buildUser(2L, "admin2", "SYSTEM_ADMIN", "ACTIVE");
        when(userMapper.findById(1L)).thenReturn(Optional.of(admin));
        BusinessException presetEx = assertThrows(BusinessException.class, () -> userService.delete(1L, admin2));
        assertEquals(ErrorCode.CANNOT_DELETE_PRESET_ADMIN, presetEx.getErrorCode());

        when(userMapper.findById(2L)).thenReturn(Optional.of(admin2));
        when(userMapper.countActiveByRole("SYSTEM_ADMIN")).thenReturn(1);
        BusinessException lastEx = assertThrows(BusinessException.class, () -> userService.delete(2L, admin));
        assertEquals(ErrorCode.LAST_SYSTEM_ADMIN, lastEx.getErrorCode());

        User target = buildUser(40L, "op40", "OPERATOR", "ACTIVE");
        when(userMapper.findById(40L)).thenReturn(Optional.of(target));
        userService.delete(40L, admin);
        assertEquals("DELETED", target.getStatus());
        verify(sessionService).invalidateUserSessions(40L);

        ArgumentCaptor<OperationLog> captor = ArgumentCaptor.forClass(OperationLog.class);
        verify(logMapper).insert(captor.capture());
        assertEquals("USER_DELETE", captor.getValue().getOperationType());
        JsonNode detail = MAPPER.readTree(captor.getValue().getDetail());
        assertEquals("ACTIVE", detail.get("before").get("status").asText());
        assertEquals("DELETED", detail.get("after").get("status").asText());

        // 已删除用户不可再编辑或删除
        BusinessException notFound = assertThrows(BusinessException.class, () -> userService.delete(40L, admin));
        assertEquals(ErrorCode.USER_NOT_FOUND, notFound.getErrorCode());
    }

    @Test
    void disableLastSystemAdminIsRejected() {
        User admin2 = buildUser(2L, "admin2", "SYSTEM_ADMIN", "ACTIVE");
        when(userMapper.findById(2L)).thenReturn(Optional.of(admin2));
        when(userMapper.countActiveByRole("SYSTEM_ADMIN")).thenReturn(1);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> userService.updateStatus(2L, "INACTIVE", admin));
        assertEquals(ErrorCode.LAST_SYSTEM_ADMIN, ex.getErrorCode());
    }

    // --- JSAICCSKCX-149: 联系方式仅允许 11 位中国大陆手机号 ---

    @Test
    void contactValidationAcceptsOnlyMainlandMobileNumbers() {
        assertTrue(VALIDATOR.validate(buildCreateReq("u_ok", "13800138000")).isEmpty());
        for (String bad : new String[]{"", "   ", "user@example.com", "010-88886666", "12800138000", "1380013800", "138001380001", "1380013800a"}) {
            assertFalse(VALIDATOR.validate(buildCreateReq("u_bad", bad)).isEmpty(), "应拒绝非法联系方式: " + bad);
            UpdateUserRequest upd = new UpdateUserRequest();
            upd.setRealName("姓名");
            upd.setRole("OPERATOR");
            upd.setContact(bad);
            assertFalse(VALIDATOR.validate(upd).isEmpty(), "UpdateUserRequest 应拒绝非法联系方式: " + bad);
        }
    }

    // --- JSAICCSKCX-146: 锁定与失败提示文案 ---

    @Test
    void loginMessagesFollowBl013ForDeletedInactiveCountdownAndLocked() {
        String ip = TestSecurityFixtures.testIp(198, 51, 100, 9);
        String wrong = TestSecurityFixtures.randomWrongSecret();
        String right = TestSecurityFixtures.randomStrongSecret();

        User deleted = buildUser(50L, "del_op", "OPERATOR", "DELETED");
        when(userMapper.findByUsername("del_op")).thenReturn(Optional.of(deleted));
        LoginRequest delReq = new LoginRequest();
        delReq.setUsername("del_op");
        delReq.setPassword(right);
        assertEquals("账号或密码错误",
                assertThrows(BusinessException.class, () -> authService.login(delReq, ip)).getMessage());

        User locked = buildUser(51L, "lock_op", "OPERATOR", "LOCKED");
        when(userMapper.findByUsername("lock_op")).thenReturn(Optional.of(locked));
        when(encoder.matches(right, "STORED-HASH")).thenReturn(true);
        LoginRequest lockReq = new LoginRequest();
        lockReq.setUsername("lock_op");
        lockReq.setPassword(right);
        BusinessException lockedEx = assertThrows(BusinessException.class, () -> authService.login(lockReq, ip));
        assertEquals(ErrorCode.ACCOUNT_LOCKED, lockedEx.getErrorCode());
        assertEquals("账号已锁定，请联系系统管理员解锁", lockedEx.getMessage());

        User active = buildUser(52L, "act_op", "OPERATOR", "ACTIVE");
        when(userMapper.findByUsername("act_op")).thenReturn(Optional.of(active));
        when(encoder.matches(wrong, "STORED-HASH")).thenReturn(false);
        LoginRequest failReq = new LoginRequest();
        failReq.setUsername("act_op");
        failReq.setPassword(wrong);
        assertEquals("密码错误，再输错 2 次账号将被锁定",
                assertThrows(BusinessException.class, () -> authService.login(failReq, ip)).getMessage());
        assertEquals("密码错误，再输错 1 次账号将被锁定",
                assertThrows(BusinessException.class, () -> authService.login(failReq, ip)).getMessage());
        BusinessException justLocked = assertThrows(BusinessException.class, () -> authService.login(failReq, ip));
        assertEquals(ErrorCode.ACCOUNT_JUST_LOCKED, justLocked.getErrorCode());
        assertEquals("连续3次密码错误，账号已锁定，请联系系统管理员解锁", justLocked.getMessage());
    }
}
