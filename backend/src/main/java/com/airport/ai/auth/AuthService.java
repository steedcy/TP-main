package com.airport.ai.auth;

import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.auth.dto.LoginRequest;
import com.airport.ai.auth.dto.LoginResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 对应5.1.1用户登录与预置角色权限 + BL-013 / SRS V2.0.1 登录失败与锁定提示优化：
 * 1. 账号不存在/已停用/已软删除：统一提示"账号或密码错误"；
 * 2. 已存在有效账号第1～2次密码错误：返回剩余尝试次数倒计时；
 * 3. 连续第3次密码错误触发锁定，以及锁定期间（即便输入正确密码）：明确提示账号已锁定，需管理员解锁。
 */
@Service
public class AuthService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final SessionService sessionService;
    private final OperationLogService operationLogService;
    private final int maxFailedAttempts;

    public AuthService(UserMapper userMapper,
                        PasswordEncoder passwordEncoder,
                        SessionService sessionService,
                        OperationLogService operationLogService,
                        @Value("${app.auth.max-failed-attempts:3}") int maxFailedAttempts) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.sessionService = sessionService;
        this.operationLogService = operationLogService;
        this.maxFailedAttempts = maxFailedAttempts;
    }

    /**
     * noRollbackFor是关键：登录失败/账号锁定/停用场景下方法体会抛出BusinessException，
     * 若不排除该异常的默认回滚，failed_login_attempts递增、锁定状态写入、失败操作记录
     * 都会随异常一起被整体回滚，导致连续3次锁定（TC_AUTH_004）和登录失败留痕（5.1.1业务规则6）失效。
     */
    @Transactional(noRollbackFor = BusinessException.class)
    public LoginResponse login(LoginRequest request, String clientIp) {
        String normalizedUsername = request.getUsername() == null
                ? ""
                : request.getUsername().trim().toLowerCase(Locale.ROOT);
        User user = userMapper.findByUsername(normalizedUsername).orElse(null);

        if (user == null || "DELETED".equals(user.getStatus())) {
            // 账号不存在或已软删除：按统一提示拒绝，写操作记录
            operationLogService.recordLogin(null, normalizedUsername, null, "FAILED", clientIp);
            throw new BusinessException(ErrorCode.LOGIN_FAILED);
        }

        if ("LOCKED".equals(user.getStatus())) {
            operationLogService.recordLogin(user.getId(), user.getUsername(), user.getRole(), "FAILED", clientIp);
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED);
        }
        if ("INACTIVE".equals(user.getStatus())) {
            operationLogService.recordLogin(user.getId(), user.getUsername(), user.getRole(), "FAILED", clientIp);
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }

        if (!passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            handleFailedLogin(user);
            operationLogService.recordLogin(user.getId(), user.getUsername(), user.getRole(), "FAILED", clientIp);
            if ("LOCKED".equals(user.getStatus())) {
                operationLogService.recordAccountLocked(user, clientIp, user.getFailedLoginAttempts());
                throw new BusinessException(ErrorCode.ACCOUNT_JUST_LOCKED,
                        "连续" + maxFailedAttempts + "次密码错误，账号已锁定，请联系系统管理员解锁");
            }
            int remaining = Math.max(0, maxFailedAttempts - user.getFailedLoginAttempts());
            throw new BusinessException(ErrorCode.LOGIN_FAILED,
                    "密码错误，再输错 " + remaining + " 次账号将被锁定");
        }

        // 登录成功：失败计数清零
        user.setFailedLoginAttempts(0);
        user.setLockedAt(null);
        user.setLockedReason(null);
        user.setLastLoginAt(LocalDateTime.now());
        userMapper.update(user);

        String token = sessionService.createSession(user.getId());
        operationLogService.recordLogin(user.getId(), user.getUsername(), user.getRole(), "SUCCESS", clientIp);

        return new LoginResponse(token, sessionService.getIdleTimeoutSeconds(),
                new LoginResponse.UserView(user.getId(), user.getUsername(), user.getRealName(), user.getRole()));
    }

    /** 连续失败达到阈值即锁定账号，对应TC_AUTH_004 */
    private void handleFailedLogin(User user) {
        int attempts = user.getFailedLoginAttempts() == null ? 0 : user.getFailedLoginAttempts();
        attempts += 1;
        user.setFailedLoginAttempts(attempts);
        user.setLastFailedLoginAt(LocalDateTime.now());
        if (attempts >= maxFailedAttempts) {
            user.setStatus("LOCKED");
            user.setLockedAt(LocalDateTime.now());
            user.setLockedReason("连续" + maxFailedAttempts + "次密码输入错误");
        }
        userMapper.update(user);
    }

    /** 退出登录同样写入操作记录（对应5.1.1业务规则6） */
    public void logout(String token, String clientIp) {
        Long userId = sessionService.touchAndGetUserId(token);
        if (userId != null) {
            userMapper.findById(userId).ifPresent(user ->
                    operationLogService.recordLogout(user.getId(), user.getUsername(), user.getRole(), clientIp));
        }
        sessionService.invalidate(token);
    }

    @Transactional
    public void unlock(Long targetUserId, User operator) {
        User user = userMapper.findById(targetUserId)
                .filter(u -> !"DELETED".equals(u.getStatus()))
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (!"LOCKED".equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.USER_NOT_LOCKED);
        }
        int failedBefore = user.getFailedLoginAttempts() == null ? 0 : user.getFailedLoginAttempts();
        user.setStatus("ACTIVE");
        user.setFailedLoginAttempts(0);
        user.setLockedAt(null);
        user.setLockedReason(null);
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.update(user);
        operationLogService.recordUnlock(user.getUsername(), operator, failedBefore);
    }
}
