package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Vectores calculados con shasum/openssl (ver el plan de la fase 2, Task 5): no se derivan de la implementación. */
class BunnySignaturesTest {

    static final String GUID = "8f1c2b9e-0000-4000-8000-000000000001";

    @Test
    void tusSignatureIsSha256OfLibraryKeyExpireAndVideo() {
        assertThat(BunnySignatures.tusSignature("12345", "test-api-key-0000", 1_767_225_600L, GUID))
                .isEqualTo("ebdd1ce240925dbba1c02dc9c4da42cc69043bc6c34aacd457c498abb818aed1");
    }

    @Test
    void playbackTokenIsSha256OfTokenKeyVideoAndExpires() {
        assertThat(BunnySignatures.playbackToken("test-token-key-0000", GUID, 1_767_226_500L))
                .isEqualTo("6675f06ee357862b4e7abef8bdd189dc0673c926cfaf94a2824d8eb8fba4af26");
    }

    @Test
    void webhookHmacCoversTheExactBytes() {
        byte[] compact = "{\"VideoLibraryId\":12345,\"VideoGuid\":\"8f1c2b9e-0000-4000-8000-000000000001\",\"Status\":3}".getBytes(StandardCharsets.UTF_8);
        byte[] spaced = "{\"VideoLibraryId\": 12345, \"VideoGuid\": \"8f1c2b9e-0000-4000-8000-000000000001\", \"Status\": 3}".getBytes(StandardCharsets.UTF_8);
        assertThat(BunnySignatures.hmacSha256Hex("test-readonly-key-0000", compact))
                .isEqualTo("4ea6d58f7a8967d0c862993f3b7e64dfec7e51bce298b0585a147a14481ddb58");
        assertThat(BunnySignatures.hmacSha256Hex("test-readonly-key-0000", spaced))
                .isEqualTo("ff23fb2353ab71c0508d97bcc42620f492db26eb34f20cacf2222a98d88f433e");
    }
}
