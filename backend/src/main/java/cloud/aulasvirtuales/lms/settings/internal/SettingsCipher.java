package cloud.aulasvirtuales.lms.settings.internal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM para los secretos de {@code platform_setting}. Formato: nonce(12 B) || ciphertext+tag. El AAD (la clave del ajuste)
 * impide mover un secreto cifrado de una clave a otra.
 */
public final class SettingsCipher {
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    private SettingsCipher(SecretKeySpec key) {
        this.key = key;
    }

    public static SettingsCipher of(byte[] key32) {
        if (key32 == null || key32.length != 32) throw new IllegalArgumentException("app.settings.master-key must decode to 32 bytes");
        return new SettingsCipher(new SecretKeySpec(key32, "AES"));
    }

    public static SettingsCipher fromBase64(String base64) {
        try {
            return of(Base64.getDecoder().decode(base64.trim()));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("app.settings.master-key must be 32 bytes in base64", e);
        }
    }

    public static SettingsCipher unconfigured() {
        return new SettingsCipher(null);
    }

    public boolean configured() { return key != null; }

    public byte[] encrypt(String aad, String plaintext) {
        requireKey();
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(nonce.length + ct.length).put(nonce).put(ct).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("could not encrypt the setting", e);
        }
    }

    public String decrypt(String aad, byte[] blob) {
        requireKey();
        if (blob == null || blob.length < NONCE_BYTES + TAG_BITS / 8) throw new IllegalStateException("encrypted setting is truncated");
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, blob, 0, NONCE_BYTES));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(blob, NONCE_BYTES, blob.length - NONCE_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("could not decrypt the setting (wrong master key or tampered value)", e);
        }
    }

    private void requireKey() {
        if (key == null) throw new IllegalStateException("SETTINGS_MASTER_KEY is not configured");
    }
}
