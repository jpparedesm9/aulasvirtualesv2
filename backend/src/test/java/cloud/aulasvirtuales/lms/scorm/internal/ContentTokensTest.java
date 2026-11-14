package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.internal.ContentTokens.Claims;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** El token del contenido: formato de Global Constraints, el vector que comparte con el Worker, caducidad y alteraciones. */
class ContentTokensTest {

    static final String KEY = "test-scorm-key";
    static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID PACKAGE = UUID.fromString("00000000-0000-0000-0000-000000000002");
    static final UUID USER = UUID.fromString("00000000-0000-0000-0000-000000000003");
    static final String ORIGIN = "https://acme.aulasvirtuales.cloud";
    static final long EXP = 1760000000L;

    /**
     * La misma cadena va copiada en la prueba del Worker ({@code scorm-worker/test/token.test.ts}): si cambia, cambian las dos. La firma se
     * calculó aparte con {@code openssl dgst -sha256 -hmac test-scorm-key} sobre el mensaje de Global Constraints.
     */
    static final String SHARED_VECTOR = "v1.00000000-0000-0000-0000-000000000001.00000000-0000-0000-0000-000000000002."
            + "00000000-0000-0000-0000-000000000003.aHR0cHM6Ly9hY21lLmF1bGFzdmlydHVhbGVzLmNsb3Vk.1760000000."
            + "44ba7f097a1cae8b83c3fec6753587091858763f15fc2ba498213362893c3f6a";

    @Test
    void sharedVectorWithTheWorker() {
        String token = ContentTokens.sign(KEY, TENANT, PACKAGE, USER, ORIGIN, EXP);
        assertThat(token).isEqualTo(SHARED_VECTOR);
        assertThat(ContentTokens.verify(KEY, token, EXP - 1)).contains(new Claims(TENANT, PACKAGE, USER, ORIGIN, EXP));
    }

    @Test
    void expiredOrTamperedIsRejected() {
        String token = ContentTokens.sign(KEY, TENANT, PACKAGE, USER, ORIGIN, EXP);
        assertThat(ContentTokens.verify(KEY, token, EXP - 1)).isPresent();
        assertThat(ContentTokens.verify(KEY, token, EXP)).as("vence en exp").isEmpty();
        assertThat(ContentTokens.verify(KEY, token, EXP + 1)).isEmpty();
        assertThat(ContentTokens.verify("otra-clave", token, EXP - 1)).as("otra clave").isEmpty();

        String[] parts = token.split("\\.");
        assertThat(parts).hasSize(7);
        // Cada campo alterado (con la firma original) se rechaza.
        UUID other = UUID.fromString("00000000-0000-0000-0000-000000000009");
        assertThat(verify(with(parts, 1, other.toString()))).isEmpty();
        assertThat(verify(with(parts, 2, other.toString()))).isEmpty();
        assertThat(verify(with(parts, 3, other.toString()))).isEmpty();
        assertThat(verify(with(parts, 4, b64("https://evil.example")))).isEmpty();
        assertThat(verify(with(parts, 5, String.valueOf(EXP + 3600)))).isEmpty();
        assertThat(verify(with(parts, 5, "0" + EXP))).as("exp con ceros a la izquierda: otra escritura").isEmpty();
        assertThat(verify(with(parts, 6, flip(parts[6])))).isEmpty();
        assertThat(verify(with(parts, 6, parts[6].toUpperCase()))).as("firma en mayúsculas").isEmpty();
        assertThat(verify(with(parts, 0, "v2"))).isEmpty();
        UUID lettered = UUID.fromString("abcdef00-0000-0000-0000-00000000000a");
        String[] letteredParts = ContentTokens.sign(KEY, lettered, PACKAGE, USER, ORIGIN, EXP).split("\\.");
        assertThat(verify(String.join(".", letteredParts))).isPresent();
        assertThat(verify(with(letteredParts, 1, lettered.toString().toUpperCase()))).as("uuid no canónico").isEmpty();
        assertThat(verify(token + ".x")).isEmpty();
        assertThat(verify(token.substring(0, token.lastIndexOf('.')))).isEmpty();
        assertThat(verify("")).isEmpty();
        assertThat(verify(null)).isEmpty();
        assertThat(ContentTokens.verify("", token, EXP - 1)).as("sin clave").isEmpty();
    }

    @Test
    void originSegmentIsBase64Url() {
        String origin = "http://acme.localhost:3000";
        String token = ContentTokens.sign(KEY, TENANT, PACKAGE, USER, origin, EXP);
        String segment = token.split("\\.")[4];
        assertThat(segment).doesNotContain("=", "+", "/");
        assertThat(new String(Base64.getUrlDecoder().decode(segment), StandardCharsets.UTF_8)).isEqualTo(origin);
        // Un origen cuyo base64 normal lleva '+' o '/' sale en base64url ('-', '_') y sin relleno.
        String tricky = "https://a?~~~.b";
        String s = ContentTokens.sign(KEY, TENANT, PACKAGE, USER, tricky, EXP).split("\\.")[4];
        assertThat(s).isEqualTo(Base64.getUrlEncoder().withoutPadding().encodeToString(tricky.getBytes(StandardCharsets.UTF_8)));
        assertThat(Base64.getEncoder().encodeToString(tricky.getBytes(StandardCharsets.UTF_8))).containsAnyOf("+", "/", "=");
        assertThat(ContentTokens.verify(KEY, ContentTokens.sign(KEY, TENANT, PACKAGE, USER, tricky, EXP), EXP - 1))
                .hasValueSatisfying(c -> assertThat(c.origin()).isEqualTo(tricky));
        // Con relleno no vale: el Worker y el backend leen el mismo segmento sin '='.
        String[] parts = token.split("\\.");
        assertThat(verify(with(parts, 4, Base64.getUrlEncoder().encodeToString("https://x.y".getBytes(StandardCharsets.UTF_8)))))
                .isEmpty();
    }

    private static java.util.Optional<Claims> verify(String token) { return ContentTokens.verify(KEY, token, EXP - 1); }

    private static String with(String[] parts, int index, String value) {
        String[] copy = parts.clone();
        copy[index] = value;
        return String.join(".", copy);
    }

    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void wellFormedLooksAtTheShapeNotTheSignature() {
        assertThat(ContentTokens.wellFormed(SHARED_VECTOR)).isTrue();
        // Firma ajena o caducado: bien formado (403 en el Worker), pero no verifica.
        assertThat(ContentTokens.wellFormed(ContentTokens.sign("otra-clave", TENANT, PACKAGE, USER, ORIGIN, EXP))).isTrue();
        assertThat(ContentTokens.wellFormed(SHARED_VECTOR.replace("v1.", "v2."))).isFalse();
        assertThat(ContentTokens.wellFormed(SHARED_VECTOR.toUpperCase())).isFalse();
        assertThat(ContentTokens.wellFormed(SHARED_VECTOR + ".x")).isFalse();
        assertThat(ContentTokens.wellFormed(null)).isFalse();
    }

    private static String flip(String hex) {
        char last = hex.charAt(hex.length() - 1);
        return hex.substring(0, hex.length() - 1) + (last == '0' ? '1' : '0');
    }
}
