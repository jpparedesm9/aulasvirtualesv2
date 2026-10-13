package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class JwtKeysTest {

    private static AuthProperties props(String pem) {
        return new AuthProperties("https://aulasvirtuales.cloud", Duration.ofMinutes(15), Duration.ofDays(30), pem, "k1",
                "/reset-password", Duration.ofHours(1), Duration.ofSeconds(30), null);
    }

    private static MockEnvironment env(String... profiles) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profiles);
        return env;
    }

    private static String pkcs8Pem(KeyPair pair) {
        String b64 = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + b64 + "\n-----END PRIVATE KEY-----";
    }

    @Test
    void blankKeyInProdFailsFast() {
        assertThatThrownBy(() -> new JwtKeys(props(""), env("prod")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("AUTH_JWT_PRIVATE_KEY_PEM es obligatoria fuera de dev/test");
        assertThatThrownBy(() -> new JwtKeys(props(null), env()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void blankKeyInDevOrTestGeneratesAnEphemeralKey() throws Exception {
        for (String profile : List.of("dev", "test")) {
            JwtKeys keys = new JwtKeys(props("  "), env(profile));
            assertThat(keys.keyId()).isEqualTo("k1");
            assertThat(keys.jwks()).containsKey("keys");
        }
    }

    @Test
    void configuredPemIsParsedInAnyProfile() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair pair = g.generateKeyPair();

        JwtKeys keys = new JwtKeys(props(pkcs8Pem(pair)), env("prod"));

        @SuppressWarnings("unchecked")
        Map<String, Object> jwk = ((List<Map<String, Object>>) keys.jwks().get("keys")).get(0);
        String modulus = Base64.getUrlEncoder().withoutPadding().encodeToString(unsigned(((RSAPublicKey) pair.getPublic()).getModulus().toByteArray()));
        assertThat(jwk.get("n")).isEqualTo(modulus);
    }

    private static byte[] unsigned(byte[] b) {
        if (b.length > 1 && b[0] == 0) return java.util.Arrays.copyOfRange(b, 1, b.length);
        return b;
    }
}
