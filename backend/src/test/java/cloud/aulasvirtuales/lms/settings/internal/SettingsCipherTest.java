package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SettingsCipherTest {

    private static byte[] key(char c) {
        byte[] k = new byte[32];
        Arrays.fill(k, (byte) c);
        return k;
    }

    @Test
    void roundTripReturnsThePlaintext() {
        SettingsCipher c = SettingsCipher.of(key('a'));
        byte[] blob = c.encrypt("storage.r2.secret_key", "s3cr3t-value");
        assertThat(new String(blob, StandardCharsets.UTF_8)).doesNotContain("s3cr3t-value");
        assertThat(c.decrypt("storage.r2.secret_key", blob)).isEqualTo("s3cr3t-value");
    }

    @Test
    void sameInputProducesDifferentCiphertexts() {
        SettingsCipher c = SettingsCipher.of(key('a'));
        assertThat(c.encrypt("k", "v")).isNotEqualTo(c.encrypt("k", "v"));
    }

    @Test
    void aadMismatchFails() {
        SettingsCipher c = SettingsCipher.of(key('a'));
        byte[] blob = c.encrypt("storage.r2.secret_key", "v");
        assertThatThrownBy(() -> c.decrypt("storage.r2.access_key", blob)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void wrongKeyFails() {
        byte[] blob = SettingsCipher.of(key('a')).encrypt("k", "v");
        assertThatThrownBy(() -> SettingsCipher.of(key('b')).decrypt("k", blob)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void truncatedBlobFails() {
        SettingsCipher c = SettingsCipher.of(key('a'));
        assertThatThrownBy(() -> c.decrypt("k", new byte[5])).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void keyMustBe32Bytes() {
        assertThatThrownBy(() -> SettingsCipher.of(new byte[16])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettingsCipher.fromBase64("dGVzdA==")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unconfiguredCipherRefusesToWork() {
        SettingsCipher c = SettingsCipher.unconfigured();
        assertThat(c.configured()).isFalse();
        assertThatThrownBy(() -> c.encrypt("k", "v")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> c.decrypt("k", new byte[40])).isInstanceOf(IllegalStateException.class);
    }
}
