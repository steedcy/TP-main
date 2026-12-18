package com.airport.ai.auth;

import com.airport.ai.auth.dto.CreateUserRequest;
import com.airport.ai.auth.dto.UpdateUserRequest;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import com.airport.ai.common.PageResult;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 对应附录B 6.2节账号管理模块。创建/重置密码/停用启用均为账号管理关键操作，
 * 写入操作记录（对应5.7.2业务规则1、3）。
 */
@Service
public class UserService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final OperationLogService operationLogService;
    private final SessionService sessionService;

    public UserService(UserMapper userMapper, PasswordEncoder passwordEncoder,
                        OperationLogService operationLogService) {
        this(userMapper, passwordEncoder, operationLogService, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public UserService(UserMapper userMapper, PasswordEncoder passwordEncoder,
                        OperationLogService operationLogService,
                        @org.springframework.beans.factory.annotation.Autowired(required = false) SessionService sessionService) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.operationLogService = operationLogService;
        this.sessionService = sessionService;
    }

    @Transactional
    public User create(CreateUserRequest request, User operator) {
        String normalizedUsername = normalizeUsername(request.getUsername());
        if (normalizedUsername.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, "请输入账号");
        }
        if (userMapper.existsByUsername(normalizedUsername)) {
            throw new BusinessException(ErrorCode.USERNAME_TAKEN);
        }
        User user = new User();
        user.setUsername(normalizedUsername);
        user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        user.setRealName(com.airport.ai.common.XssSanitizer.escapeHtml(trimOrNull(request.getRealName())));
        user.setRole(request.getRole());
        user.setContact(com.airport.ai.common.XssSanitizer.escapeHtml(trimOrNull(request.getContact())));
        user.setStatus("ACTIVE");
        try {
            userMapper.insert(user);
        } catch (DataIntegrityViolationException ex) {
            if (isUsernameUniqueViolation(ex)) {
                throw new BusinessException(ErrorCode.USERNAME_TAKEN);
            }
            throw ex;
        }
        // 详情只放非敏感的关键字段，不含密码或摘要（DEF-S3-009、F028.R03）
        Map<String, Object> created = new LinkedHashMap<>();
        created.put("action", "CREATE");
        created.put("before", null);
        created.put("after", accountSummary(user));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "USER_CREATE", user.getUsername(), "SUCCESS", null, created);
        return user;
    }

    public PageResult<User> list(String status, int page, int size) {
        PageHelper.startPage(page, size);
        if (status != null && !status.isBlank()) {
            return PageResult.of(new PageInfo<>(userMapper.findByStatusPaged(status)));
        }
        return PageResult.of(new PageInfo<>(userMapper.findAllPaged()));
    }

    @Transactional
    public User update(Long userId, UpdateUserRequest request, User operator) {
        User user = findExistingUser(userId);
        boolean roleChanged = !Objects.equals(request.getRole(), user.getRole());
        if (userId.equals(operator.getId()) && roleChanged) {
            throw new BusinessException(ErrorCode.CANNOT_MODIFY_SELF_ROLE);
        }
        if (roleChanged && "SYSTEM_ADMIN".equals(user.getRole()) && !"SYSTEM_ADMIN".equals(request.getRole())
                && "ACTIVE".equals(user.getStatus()) && userMapper.countActiveByRole("SYSTEM_ADMIN") <= 1) {
            throw new BusinessException(ErrorCode.LAST_SYSTEM_ADMIN);
        }
        Map<String, Object> before = accountSummary(user);
        String nextRealName = com.airport.ai.common.XssSanitizer.escapeHtml(trimOrNull(request.getRealName()));
        String nextContact = com.airport.ai.common.XssSanitizer.escapeHtml(trimOrNull(request.getContact()));
        boolean realNameChanged = !Objects.equals(nextRealName, user.getRealName());
        boolean contactChanged = !Objects.equals(nextContact, user.getContact());

        user.setRealName(nextRealName);
        user.setRole(request.getRole());
        user.setContact(nextContact);
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.update(user);
        if (roleChanged && sessionService != null) {
            sessionService.invalidateUserSessions(userId);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", "UPDATE");
        detail.put("before", before);
        detail.put("after", accountSummary(user));
        detail.put("realNameChanged", realNameChanged);
        detail.put("contactChanged", contactChanged);
        detail.put("roleChanged", roleChanged);
        detail.put("target", accountSummary(user));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "USER_UPDATE", user.getUsername(), "SUCCESS", null, detail);
        return user;
    }

    @Transactional
    public void delete(Long userId, User operator) {
        if (userId.equals(operator.getId())) {
            throw new BusinessException(ErrorCode.CANNOT_DELETE_SELF);
        }
        User user = findExistingUser(userId);
        if ("admin".equalsIgnoreCase(user.getUsername())) {
            throw new BusinessException(ErrorCode.CANNOT_DELETE_PRESET_ADMIN);
        }
        if ("SYSTEM_ADMIN".equals(user.getRole()) && "ACTIVE".equals(user.getStatus())
                && userMapper.countActiveByRole("SYSTEM_ADMIN") <= 1) {
            throw new BusinessException(ErrorCode.LAST_SYSTEM_ADMIN);
        }
        Map<String, Object> before = accountSummary(user);
        user.setStatus("DELETED");
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.update(user);
        if (sessionService != null) {
            sessionService.invalidateUserSessions(userId);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", "DELETE");
        detail.put("before", before);
        detail.put("after", accountSummary(user));
        detail.put("target", accountSummary(user));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "USER_DELETE", user.getUsername(), "SUCCESS", null, detail);
    }

    @Transactional
    public void resetPassword(Long userId, String newPassword, User operator) {
        User user = findExistingUser(userId);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        // JSAICCSKCX-150 / SRS V2.0.1: 重置密码同步清零失败计数与最后失败时间，严禁自动解除 LOCKED 状态
        user.setFailedLoginAttempts(0);
        user.setLastFailedLoginAt(null);
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.update(user);
        // 会话注销或重置后旧Token立即失效（SRS_NF001防劫持）
        if (sessionService != null) {
            sessionService.invalidateUserSessions(userId);
        }
        // 只记录“已重置”这一事实，新密码和哈希都不进日志
        Map<String, Object> reset = new LinkedHashMap<>();
        reset.put("action", "RESET_PASSWORD");
        reset.put("passwordChanged", true);
        reset.put("target", accountSummary(user));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "PASSWORD_RESET", user.getUsername(), "SUCCESS", null, reset);
    }

    @Transactional
    public void updateStatus(Long userId, String status, User operator) {
        if (userId.equals(operator.getId()) && "INACTIVE".equals(status)) {
            throw new BusinessException(ErrorCode.CANNOT_DISABLE_SELF);
        }
        User user = findExistingUser(userId);
        if ("INACTIVE".equals(status) && "SYSTEM_ADMIN".equals(user.getRole())
                && "ACTIVE".equals(user.getStatus()) && userMapper.countActiveByRole("SYSTEM_ADMIN") <= 1) {
            throw new BusinessException(ErrorCode.LAST_SYSTEM_ADMIN);
        }
        String before = user.getStatus();
        user.setStatus(status);
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.update(user);
        // 账号停用或锁定后旧Token立即失效（SRS_NF001防劫持）
        if (!"ACTIVE".equals(status) && sessionService != null) {
            sessionService.invalidateUserSessions(userId);
        }
        // 变更前后的状态摘要，便于在操作记录详情里直接看出改了什么（DEF-S3-009）
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("action", "STATUS_CHANGE");
        change.put("before", Map.of("status", before == null ? "" : before));
        change.put("after", Map.of("status", status));
        change.put("target", accountSummary(user));
        operationLogService.record(operator.getId(), operator.getUsername(), operator.getRole(),
                "USER_STATUS_CHANGE", user.getUsername() + " -> " + status, "SUCCESS", null, change);
    }

    private User findExistingUser(Long userId) {
        return userMapper.findById(userId)
                .filter(u -> !"DELETED".equals(u.getStatus()))
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
    }

    public static String normalizeUsername(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    private static String trimOrNull(String value) {
        return value == null ? null : value.trim();
    }

    public static boolean isUsernameUniqueViolation(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("uq_users_username_active_lower_trim")
                        || lower.contains("users_username_key")) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    /** 操作记录里用的账号摘要：只有用户名、角色、状态，不含密码摘要、联系方式等。 */
    static Map<String, Object> accountSummary(User user) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("username", user.getUsername());
        summary.put("role", user.getRole());
        summary.put("status", user.getStatus());
        return summary;
    }
}
