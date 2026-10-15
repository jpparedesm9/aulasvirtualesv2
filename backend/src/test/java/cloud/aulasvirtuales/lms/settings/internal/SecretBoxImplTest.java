package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class SecretBoxImplTest {

    private final SettingsCipher cipher = SettingsCipher.of(new byte[32]);
    private final SecretBoxImpl box = new SecretBoxImpl(cipher);

    @Test
    void roundTripsWithoutLeakingThePlaintextAndIsBoundToItsContext() {
        byte[] sealed = box.seal("withdrawal:1", "{\"accountNumber\":\"220133445566\"}");
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain("220133445566");
        assertThat(box.open("withdrawal:1", sealed)).isEqualTo("{\"accountNumber\":\"220133445566\"}");
        assertThatThrownBy(() -> box.open("withdrawal:2", sealed)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aSettingSealedWithTheSameKeyCannotBeOpenedAsABoxValue() {
        byte[] setting = cipher.encrypt("withdrawal:1", "secreto");   // AAD sin el prefijo «secretbox:»
        assertThatThrownBy(() -> box.open("withdrawal:1", setting)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reportsAvailabilityAndRejectsABlankContext() {
        assertThat(box.available()).isTrue();
        assertThat(new SecretBoxImpl(SettingsCipher.unconfigured()).available()).isFalse();
        assertThatThrownBy(() -> box.seal(" ", "x")).isInstanceOf(IllegalArgumentException.class);
    }
}
