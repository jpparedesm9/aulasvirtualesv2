package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/** El Worker (`media-worker/test/token.test.ts`) fija el mismo vector: clave, key y exp → sig. */
class EdgeUrlSignerTest {

    static final String SECRET = "test-signing-key";
    static final String KEY = "t/00000000-0000-0000-0000-000000000001/prv/2026/00000000-0000-0000-0000-000000000002";
    static final long EXP = 1760000000L;
    static final String SIG = "1a0549f1fa4579082f3c266cb304ac999a905ce777270a43099c3143619c0cbd";

    @Test
    void signMatchesTheSharedVector() {
        assertThat(EdgeUrlSigner.sign(SECRET, KEY, EXP)).isEqualTo(SIG);
    }

    @Test
    void urlCarriesKeyExpAndSig() {
        assertThat(EdgeUrlSigner.url("https://media.test/", SECRET, KEY, Instant.ofEpochSecond(EXP)))
                .isEqualTo("https://media.test/v/" + KEY + "?exp=1760000000&sig=" + SIG);
    }
}
