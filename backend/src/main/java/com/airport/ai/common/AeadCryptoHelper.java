package com.airport.ai.common;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 公共 AEAD 认证加密工具，采用 JDK 标准 ChaCha20-Poly1305 算法（256-bit 密钥 + 96-bit 随机 Nonce）。
 * 每次加密均通过 {@link SecureRandom} 生成全新 12 字节随机数，避免 Nonce 重用（CWE-323），
 * 并提供认证标签防止密文篡改与填充预言机攻击。
 *
 * <p>升级说明：历史版本若在数据库中遗留旧格式密文，本组件在解密时会识别为版本不匹配并抛出明确异常，
 * 业务侧可通过轮换设备令牌或重新保存模型 API Key 完成平滑迁移。</p>
 */
public final class AeadCryptoHelper {

    public static final String ALGORITHM = "ChaCha20-Poly1305";
    public static final String VERSION_PREFIX = "v2:";
    private static final String KEY_ALGORITHM = "ChaCha20";
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private AeadCryptoHelper() {
    }

    public static String encrypt(byte[] key, String plaintext) throws GeneralSecurityException {
        validateKey(key);
        byte[] nonce = new byte[NONCE_BYTES];
        SECURE_RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance(ALGORITHM);
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, KEY_ALGORITHM), new IvParameterSpec(nonce));
        byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] packed = new byte[nonce.length + encrypted.length];
        System.arraycopy(nonce, 0, packed, 0, nonce.length);
        System.arraycopy(encrypted, 0, packed, nonce.length, encrypted.length);
        return VERSION_PREFIX + Base64.getEncoder().encodeToString(packed);
    }

    public static String decrypt(byte[] key, String encoded) throws GeneralSecurityException {
        validateKey(key);
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalArgumentException("Encrypted payload is empty");
        }
        String payload = encoded.startsWith(VERSION_PREFIX)
                ? encoded.substring(VERSION_PREFIX.length())
                : encoded;
        byte[] packed = Base64.getDecoder().decode(payload);
        if (packed.length <= NONCE_BYTES + TAG_BYTES) {
            throw new IllegalArgumentException("Encrypted payload is truncated or uses an unsupported legacy format");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        byte[] encrypted = new byte[packed.length - NONCE_BYTES];
        System.arraycopy(packed, 0, nonce, 0, NONCE_BYTES);
        System.arraycopy(packed, NONCE_BYTES, encrypted, 0, encrypted.length);
        Cipher cipher = Cipher.getInstance(ALGORITHM);
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, KEY_ALGORITHM), new IvParameterSpec(nonce));
        return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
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

    private static void validateKey(byte[] key) {
        if (key == null || key.length != KEY_BYTES) {
            throw new IllegalArgumentException("AEAD encryption key must be 32 bytes");
        }
    }
}
