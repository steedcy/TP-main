package com.airport.ai.common;

import org.springframework.security.crypto.encrypt.AesBytesEncryptor;
import org.springframework.security.crypto.keygen.KeyGenerators;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * 公共 AEAD 认证加密工具，基于 Spring Security 标准 {@link AesBytesEncryptor}（AES-256-GCM）。
 * 每次加密均通过 {@link KeyGenerators#secureRandom(int)} 生成全新 16 字节随机 IV，避免 Nonce 重用（CWE-323），
 * 并提供 128-bit GCM 认证标签防止密文篡改与填充预言机攻击。
 *
 * <p>升级说明：历史版本若在数据库中遗留旧格式密文，本组件在解密时会识别为版本不匹配并抛出明确异常，
 * 业务侧可通过轮换设备令牌或重新保存模型 API Key 完成平滑迁移。</p>
 */
public final class AeadCryptoHelper {

    public static final String VERSION_PREFIX = "v3:";
    private static final String KEY_ALGORITHM = "AES";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 16;
    private static final int TAG_BYTES = 16;

    private AeadCryptoHelper() {
    }

    public static String encrypt(byte[] key, String plaintext) throws GeneralSecurityException {
        validateKey(key);
        if (plaintext == null) {
            throw new IllegalArgumentException("Plaintext must not be null");
        }
        try {
            AesBytesEncryptor encryptor = createEncryptor(key);
            byte[] packed = encryptor.encrypt(plaintext.getBytes(StandardCharsets.UTF_8));
            return VERSION_PREFIX + Base64.getEncoder().encodeToString(packed);
        } catch (IllegalStateException ex) {
            if (ex.getCause() instanceof GeneralSecurityException gse) {
                throw gse;
            }
            throw ex;
        }
    }

    public static String decrypt(byte[] key, String encoded) throws GeneralSecurityException {
        validateKey(key);
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalArgumentException("Encrypted payload is empty");
        }
        if (!encoded.startsWith(VERSION_PREFIX)) {
            throw new IllegalArgumentException("Encrypted payload uses an unsupported legacy format");
        }
        String payload = encoded.substring(VERSION_PREFIX.length());
        byte[] packed = Base64.getDecoder().decode(payload);
        if (packed.length < IV_BYTES + TAG_BYTES) {
            throw new IllegalArgumentException("Encrypted payload is truncated or uses an unsupported legacy format");
        }
        try {
            AesBytesEncryptor encryptor = createEncryptor(key);
            byte[] plain = encryptor.decrypt(packed);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (IllegalStateException ex) {
            if (ex.getCause() instanceof GeneralSecurityException gse) {
                throw gse;
            }
            throw ex;
        }
    }

    public static byte[] deriveKey(String secret) {
        return sha256(secret.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256不可用", ex);
        }
    }

    private static AesBytesEncryptor createEncryptor(byte[] key) {
        return new AesBytesEncryptor(
                new SecretKeySpec(key, KEY_ALGORITHM),
                KeyGenerators.secureRandom(IV_BYTES),
                AesBytesEncryptor.CipherAlgorithm.GCM
        );
    }

    private static void validateKey(byte[] key) {
        if (key == null || key.length != KEY_BYTES) {
            throw new IllegalArgumentException("AEAD encryption key must be 32 bytes");
        }
    }
}
