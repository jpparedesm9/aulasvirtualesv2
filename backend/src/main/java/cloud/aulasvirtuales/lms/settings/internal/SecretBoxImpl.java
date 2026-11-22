package cloud.aulasvirtuales.lms.settings.internal;

import cloud.aulasvirtuales.lms.settings.SecretBox;
import org.springframework.stereotype.Component;

/**
 * Class: SecretBoxImpl
 *
 * {@link SecretBox} over {@link SettingsCipher}; the AAD prefix separates these values from the encrypted settings (whose AAD is the key).
 */
@Component
class SecretBoxImpl implements SecretBox {

    private static final String PREFIX = "secretbox:";
    private final SettingsCipher cipher;

    SecretBoxImpl(SettingsCipher cipher) { this.cipher = cipher; }

    @Override
    public boolean available() { return cipher.configured(); }

    @Override
    public byte[] seal(String context, String plaintext) { return cipher.encrypt(aad(context), plaintext); }

    @Override
    public String open(String context, byte[] sealed) { return cipher.decrypt(aad(context), sealed); }

    private static String aad(String context) {
        if (context == null || context.isBlank()) throw new IllegalArgumentException("context is required");
        return PREFIX + context;
    }
}
