package com.airport.ai.auth;

import com.airport.ai.auth.dto.LoginRequest;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.event.OperationLog;
import com.airport.ai.event.OperationLogMapper;
import com.airport.ai.testsupport.TestSecurityFixtures;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** DEF-S3-056 / TC-002.S3：第3次错密触发锁定时，除LOGIN/FAILED外写入独立可识别的ACCOUNT_LOCKED审计。 */
class AuthServiceLockoutAuditTest {

    private final UserMapper userMapper = mock(UserMapper.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final OperationLogMapper logMapper = mock(OperationLogMapper.class);
    private final AuthService service = new AuthService(userMapper, encoder, mock(SessionService.class),
            new OperationLogService(logMapper), 3);

    private LoginRequest request(String credential) {
        LoginRequest r = new LoginRequest();
        r.setUsername("alice");
        r.setPassword(credential);
        return r;
    }

    private User alice(int attempts) {
        User u = new User();
        u.setId(9L);
        u.setUsername("alice");
        u.setRole("OPERATOR");
        u.setStatus("ACTIVE");
        u.setPasswordHash("hash");
        u.setFailedLoginAttempts(attempts);
        return u;
    }

    @Test
    void thirdFailureWritesFailedLoginAndAccountLockedRecords() {
        User u = alice(2);
        when(userMapper.findByUsername("alice")).thenReturn(Optional.of(u));
        when(encoder.matches(any(), any())).thenReturn(false);

        String wrongSecret = TestSecurityFixtures.randomWrongSecret();
        String clientIp = TestSecurityFixtures.testIp(192, 0, 2, 9);
        BusinessException ex = assertThrows(BusinessException.class, () -> service.login(request(wrongSecret), clientIp));
        assertEquals(ErrorCode.ACCOUNT_JUST_LOCKED, ex.getErrorCode());
        assertEquals("连续3次密码错误，账号已锁定，请联系系统管理员解锁", ex.getMessage());
        assertEquals("LOCKED", u.getStatus());

        ArgumentCaptor<OperationLog> logs = ArgumentCaptor.forClass(OperationLog.class);
        verify(logMapper, times(2)).insert(logs.capture());
        OperationLog failed = logs.getAllValues().get(0);
        OperationLog locked = logs.getAllValues().get(1);
        assertEquals("LOGIN", failed.getOperationType());
        assertEquals("FAILED", failed.getOperationResult());
        assertEquals("ACCOUNT_LOCKED", locked.getOperationType());
        assertEquals("alice", locked.getOperationTarget());
        assertEquals(clientIp, locked.getSourceIp());
        assertFalse(String.valueOf(locked.getDetail()).contains(wrongSecret));
    }

    @Test
    void failureBelowThresholdDoesNotWriteLockRecord() {
        User u = alice(0);
        when(userMapper.findByUsername("alice")).thenReturn(Optional.of(u));
        when(encoder.matches(any(), any())).thenReturn(false);

        String wrongSecret = TestSecurityFixtures.randomWrongSecret();
        String clientIp = TestSecurityFixtures.testIp(192, 0, 2, 9);
        BusinessException ex = assertThrows(BusinessException.class, () -> service.login(request(wrongSecret), clientIp));
        assertEquals(ErrorCode.LOGIN_FAILED, ex.getErrorCode());
        assertEquals("密码错误，再输错 2 次账号将被锁定", ex.getMessage());

        ArgumentCaptor<OperationLog> logs = ArgumentCaptor.forClass(OperationLog.class);
        verify(logMapper, times(1)).insert(logs.capture());
        assertEquals("LOGIN", logs.getValue().getOperationType());
    }
}
