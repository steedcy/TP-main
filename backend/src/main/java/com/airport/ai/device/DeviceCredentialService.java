package com.airport.ai.device;

import com.airport.ai.common.AeadCryptoHelper;
import com.airport.ai.common.BusinessException;
import com.airport.ai.common.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;

/** Issues per-device bearer tokens, storing only a lookup hash and encrypted outbound copy. */
@Service
public class DeviceCredentialService {

    private final DeviceMapper deviceMapper;
    private final DeviceAgentMapper deviceAgentMapper;
    private final SecureRandom secureRandom = new SecureRandom();
    private final byte[] encryptionKey;

    public DeviceCredentialService(DeviceMapper deviceMapper,
                                   DeviceAgentMapper deviceAgentMapper,
                                   @Value("${app.device.credential-encryption-key:}") String configuredKey) {
        this.deviceMapper = deviceMapper;
        this.deviceAgentMapper = deviceAgentMapper;
        this.encryptionKey = configuredKey == null || configuredKey.isBlank()
                ? null : AeadCryptoHelper.deriveKey(configuredKey);
    }

    @Transactional
    public IssuedToken rotate(String deviceCode) {
        Device device = deviceMapper.findByDeviceCode(deviceCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEVICE_NOT_FOUND));
        byte[] random = new byte[32];
        secureRandom.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        LocalDateTime issuedAt = LocalDateTime.now();
        deviceMapper.updateDeviceToken(device.getId(), hashToken(token), encrypt(token), issuedAt);
        return new IssuedToken(token, issuedAt);
    }

    public String tokenFor(Device device) {
        if (device.getDeviceTokenCiphertext() == null || device.getDeviceTokenCiphertext().isBlank()) {
            throw new BusinessException(ErrorCode.DEVICE_TOKEN_NOT_CONFIGURED);
        }
        return decrypt(device.getDeviceTokenCiphertext());
    }

    public boolean isEncryptionKeyConfigured() {
        return encryptionKey != null;
    }

    /** Returns true only when ciphertext exists and can be decrypted with the current key. */
    public boolean hasUsableToken(Device device) {
        if (device == null || device.getDeviceTokenCiphertext() == null || device.getDeviceTokenCiphertext().isBlank()) {
            return false;
        }
        if (encryptionKey == null) {
            return false;
        }
        try {
            decrypt(device.getDeviceTokenCiphertext());
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public boolean matchesDeviceCode(String deviceCode, String presentedToken) {
        if (presentedToken == null || presentedToken.isBlank()) return false;
        return deviceMapper.findByDeviceCode(deviceCode)
                .map(device -> matches(device.getDeviceTokenHash(), presentedToken))
                .orElse(false);
    }

    public boolean matchesAgentCode(String agentCode, String presentedToken) {
        if (presentedToken == null || presentedToken.isBlank()) return false;
        return deviceAgentMapper.findByAgentCode(agentCode)
                .flatMap(agent -> deviceMapper.findById(agent.getDeviceId()))
                .map(device -> matches(device.getDeviceTokenHash(), presentedToken))
                .orElse(false);
    }

    private boolean matches(String expectedHash, String token) {
        if (expectedHash == null || expectedHash.isBlank()) return false;
        byte[] expected = expectedHash.getBytes(StandardCharsets.US_ASCII);
        byte[] actual = hashToken(token).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual);
    }

    private String hashToken(String token) {
        return HexFormat.of().formatHex(AeadCryptoHelper.sha256(token.getBytes(StandardCharsets.UTF_8)));
    }

    private String encrypt(String plaintext) {
        byte[] key = requireEncryptionKey();
        try {
            return AeadCryptoHelper.encrypt(key, plaintext);
        } catch (Exception ex) {
            throw new IllegalStateException("无法加密设备访问令牌", ex);
        }
    }

    private String decrypt(String encoded) {
        byte[] key = requireEncryptionKey();
        try {
            return AeadCryptoHelper.decrypt(key, encoded);
        } catch (Exception ex) {
            throw new IllegalStateException("无法解密设备访问令牌；请检查 DEVICE_CREDENTIAL_ENCRYPTION_KEY 或重新轮换设备令牌", ex);
        }
    }

    private byte[] requireEncryptionKey() {
        if (encryptionKey == null) {
            throw new BusinessException(ErrorCode.DEVICE_CREDENTIAL_KEY_NOT_CONFIGURED,
                    "请先配置DEVICE_CREDENTIAL_ENCRYPTION_KEY（建议至少32个随机字符）");
        }
        return encryptionKey;
    }

    public record IssuedToken(String token, LocalDateTime issuedAt) {}
}
