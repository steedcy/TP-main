package com.airport.ai.common;

import com.airport.ai.testsupport.TestSecurityFixtures;
import org.junit.jupiter.api.Test;

import java.security.GeneralSecurityException;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class AeadCryptoHelperTest {

    @Test
    void encryptAndDecryptRoundTripWithUniqueRandomIv() throws Exception {
        byte[] key = AeadCryptoHelper.deriveKey(TestSecurityFixtures.randomStrongSecret());
        String plaintext = "airport-secret-payload-" + TestSecurityFixtures.randomToken("key");

        String encrypted1 = AeadCryptoHelper.encrypt(key, plaintext);
        String encrypted2 = AeadCryptoHelper.encrypt(key, plaintext);

        assertTrue(encrypted1.startsWith(AeadCryptoHelper.VERSION_PREFIX));
        assertNotEquals(encrypted1, encrypted2, "每次加密必须使用全新随机 IV");
        assertEquals(plaintext, AeadCryptoHelper.decrypt(key, encrypted1));
        assertEquals(plaintext, AeadCryptoHelper.decrypt(key, encrypted2));
    }

    @Test
    void supportsEmptyPlaintextAndRejectsTamperedOrLegacyPayload() throws Exception {
        byte[] key = AeadCryptoHelper.deriveKey(TestSecurityFixtures.randomStrongSecret());

        String emptyEncrypted = AeadCryptoHelper.encrypt(key, "");
        assertEquals("", AeadCryptoHelper.decrypt(key, emptyEncrypted));

        String encrypted = AeadCryptoHelper.encrypt(key, "sensitive-value");
        byte[] bytes = Base64.getDecoder().decode(encrypted.substring(AeadCryptoHelper.VERSION_PREFIX.length()));
        bytes[bytes.length - 1] ^= 0x01;
        String tampered = AeadCryptoHelper.VERSION_PREFIX + Base64.getEncoder().encodeToString(bytes);

        assertThrows(GeneralSecurityException.class, () -> AeadCryptoHelper.decrypt(key, tampered));
        assertThrows(IllegalArgumentException.class, () -> AeadCryptoHelper.decrypt(key, "v2:legacyPayload"));
        assertThrows(IllegalArgumentException.class, () -> AeadCryptoHelper.encrypt(new byte[16], "short-key"));
    }
}
