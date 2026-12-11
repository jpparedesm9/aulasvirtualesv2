package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.auth.SsoProviders;
import cloud.aulasvirtuales.lms.support.FakeOidc;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.PlainHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** OIDC client against the fake Google and Microsoft of {@link FakeOidc} (no Spring: real HTTP to 127.0.0.1). */
class OidcClientTest {

    static final String CLIENT_ID = "client-123.apps.example";
    static final String SECRET = "test-client-secret-0001";
    static final String TENANT = "6f1c2d3e-4a5b-4c6d-8e7f-0a1b2c3d4e5f";
    static final String OTHER_TENANT = "11111111-2222-4333-8444-555555555555";

    final FakeOidc fake = FakeOidc.get();
    final SsoProviders providers = new SsoProviders() {
        @Override public boolean configured(String provider) { return credentials(provider).isPresent(); }

        @Override public Optional<Credentials> credentials(String provider) {
            return "google".equals(provider) || "microsoft".equals(provider) ? Optional.of(new Credentials(CLIENT_ID, SECRET)) : Optional.empty();
        }
    };

    OidcClient client;

    @BeforeEach
    void setUp() {
        fake.reset();
        client = clientWithTimeout(Duration.ofSeconds(5));
    }

    @AfterEach
    void tearDown() { fake.reset(); }

    OidcClient clientWithTimeout(Duration timeout) {
        OidcProperties props = new OidcProperties("https://aulasvirtuales.cloud/", fake.baseUrl(), fake.baseUrl(), timeout, null, null, null, null, null);
        return new OidcClient(props, new OidcDiscovery(props), providers);
    }

    static String code() { return "code-" + UUID.randomUUID(); }

    JWTClaimsSet.Builder google(String nonce) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder().issuer(fake.baseUrl()).audience(CLIENT_ID).subject("110169484474386276334")
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(600))).claim("nonce", nonce)
                .claim("email", "Maria@Colegio.EDU.ec").claim("email_verified", true).claim("hd", "colegio.edu.ec").claim("name", "María Pérez");
    }

    JWTClaimsSet.Builder microsoft(String tid, String nonce) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder().issuer(fake.baseUrl() + "/" + tid + "/v2.0").audience(CLIENT_ID).subject("pairwise-sub-abc")
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(600))).claim("nonce", nonce).claim("tid", tid)
                .claim("oid", "00000000-0000-0000-66f3-3332eca7ea81").claim("preferred_username", "ana@colegio.edu.ec").claim("name", "Ana");
    }

    static Map<String, String> query(URI uri) {
        Map<String, String> out = new HashMap<>();
        for (String pair : uri.getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    /** Fails with the generic notice and for the expected reason (the message, which only goes to the log). */
    static void assertFailed(ThrowingCallable call, String reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(SsoFailure.class, e -> {
            assertThat(e.code()).isEqualTo("failed");
            assertThat(e.getMessage()).contains(reason);
        });
    }

    @Test
    void authorizationUrlCarriesPkceStateNonceAndSelectAccount() {
        URI google = client.authorizationUrl("google", "st-123", "no-456", "ch-789");
        assertThat(google.toString()).startsWith(fake.baseUrl() + "/o/oauth2/v2/auth?");
        assertThat(query(google)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "client_id", CLIENT_ID,
                "response_type", "code",
                "response_mode", "query",
                "scope", "openid email profile",
                "redirect_uri", "https://aulasvirtuales.cloud/sso/callback/google",
                "state", "st-123",
                "nonce", "no-456",
                "code_challenge", "ch-789",
                "code_challenge_method", "S256",
                "prompt", "select_account"));
        assertThat(google.getRawQuery()).doesNotContain(SECRET).contains("scope=openid%20email%20profile");

        URI microsoft = client.authorizationUrl("microsoft", "st-a", "no-b", "ch-c");
        assertThat(microsoft.toString()).startsWith(fake.baseUrl() + "/common/oauth2/v2.0/authorize?");
        assertThat(query(microsoft)).containsEntry("redirect_uri", "https://aulasvirtuales.cloud/sso/callback/microsoft")
                .containsEntry("code_challenge_method", "S256").containsEntry("prompt", "select_account").containsEntry("state", "st-a");
    }

    @Test
    void authorizationUrlForAnUnknownProviderIsRefused() {
        assertThatThrownBy(() -> client.authorizationUrl("github", "s", "n", "c")).isInstanceOf(SsoFailure.class);
    }

    @Test
    void exchangesTheCodeWithPkceAndTheSecretAndReturnsTheGoogleIdentity() {
        String code = code();
        fake.tokenFor(code, fake.sign(google("n-1").build()));

        VerifiedIdentity id = client.exchange("google", code, "verifier-xyz", "n-1");

        assertThat(id).isEqualTo(new VerifiedIdentity("google", "110169484474386276334", "maria@colegio.edu.ec", true, "colegio.edu.ec", "María Pérez"));
        assertThat(fake.tokenRequest(code)).containsEntry("grant_type", "authorization_code").containsEntry("code_verifier", "verifier-xyz")
                .containsEntry("client_id", CLIENT_ID).containsEntry("client_secret", SECRET)
                .containsEntry("redirect_uri", "https://aulasvirtuales.cloud/sso/callback/google");
    }

    @Test
    void microsoftIdentityIsTenantPlusObjectId() {
        String code = code();
        fake.tokenFor(code, fake.sign(microsoft(TENANT, "n-2").build()));

        VerifiedIdentity id = client.exchange("microsoft", code, "v", "n-2");

        assertThat(id.subject()).isEqualTo(TENANT + ":00000000-0000-0000-66f3-3332eca7ea81");
        assertThat(id.email()).isEqualTo("ana@colegio.edu.ec");
        assertThat(id.managed()).isTrue();
        assertThat(fake.tokenRequest(code)).containsEntry("redirect_uri", "https://aulasvirtuales.cloud/sso/callback/microsoft");
    }

    @Test
    void rejectsBadSignature() throws Exception {
        RSAKey impostor = new RSAKeyGenerator(2048).keyID(fake.signingKey().getKeyID()).generate();
        String code = code();
        fake.tokenFor(code, FakeOidc.signWith(impostor, google("n").build()));
        assertFailed(() -> client.exchange("google", code, "v", "n"), "Invalid signature");
    }

    @Test
    void rejectsUnsignedAndHmacTokens() throws Exception {
        String plain = code();
        fake.tokenFor(plain, new PlainJWT(new PlainHeader(), google("n").build()).serialize());
        assertFailed(() -> client.exchange("google", plain, "v", "n"), "not a signed JWT");

        // HS256 with the client secret as the key: the classic algorithm confusion attack
        SignedJWT hmac = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).keyID(fake.signingKey().getKeyID()).build(), google("n").build());
        hmac.sign(new MACSigner((SECRET + SECRET).getBytes(StandardCharsets.UTF_8)));
        String hs = code();
        fake.tokenFor(hs, hmac.serialize());
        assertFailed(() -> client.exchange("google", hs, "v", "n"), "alg HS256");
    }

    @Test
    void rejectsWrongAudience() {
        String code = code();
        fake.tokenFor(code, fake.sign(google("n").audience("other-app").build()));
        assertFailed(() -> client.exchange("google", code, "v", "n"), "aud claim rejected");

        String extra = code();
        fake.tokenFor(extra, fake.sign(google("n").audience(java.util.List.of(CLIENT_ID, "other-app")).build()));
        assertFailed(() -> client.exchange("google", extra, "v", "n"), "audience is not exactly the client id");
    }

    @Test
    void rejectsExpired() {
        Instant past = Instant.now().minus(Duration.ofMinutes(10));
        String code = code();
        fake.tokenFor(code, fake.sign(google("n").issueTime(Date.from(past)).expirationTime(Date.from(past.plusSeconds(300))).build()));
        assertFailed(() -> client.exchange("google", code, "v", "n"), "Expired JWT");
    }

    @Test
    void rejectsTokenIssuedInTheFuture() {
        Instant future = Instant.now().plus(Duration.ofMinutes(10));
        String code = code();
        fake.tokenFor(code, fake.sign(google("n").issueTime(Date.from(future)).expirationTime(Date.from(future.plusSeconds(600))).build()));
        assertFailed(() -> client.exchange("google", code, "v", "n"), "issued in the future");
    }

    @Test
    void rejectsNonceMismatch() {
        String code = code();
        fake.tokenFor(code, fake.sign(google("other-nonce").build()));
        assertFailed(() -> client.exchange("google", code, "v", "n"), "nonce mismatch");

        String missing = code();
        fake.tokenFor(missing, fake.sign(google("n").claim("nonce", null).build()));
        assertFailed(() -> client.exchange("google", missing, "v", "n"), "missing required claims: [nonce]");
    }

    @Test
    void rejectsWrongGoogleIssuer() {
        String code = code();
        fake.tokenFor(code, fake.sign(google("n").issuer("https://evil.example").build()));
        assertFailed(() -> client.exchange("google", code, "v", "n"), "issuer mismatch");
    }

    @Test
    void rejectsMicrosoftIssuerForOtherTenant() {
        String code = code();
        fake.tokenFor(code, fake.sign(microsoft(TENANT, "n").issuer(fake.baseUrl() + "/" + OTHER_TENANT + "/v2.0").build()));
        assertFailed(() -> client.exchange("microsoft", code, "v", "n"), "issuer mismatch");

        String template = code();   // the templated issuer of the common metadata is never valid
        fake.tokenFor(template, fake.sign(microsoft(TENANT, "n").issuer(fake.baseUrl() + "/{tenantid}/v2.0").build()));
        assertFailed(() -> client.exchange("microsoft", template, "v", "n"), "issuer mismatch");
    }

    @Test
    void rejectsProviderErrorAndMissingCredentials() {
        assertFailed(() -> client.exchange("google", "code-nobody-knows", "v", "n"), "status 400 error=invalid_grant");   // the provider answers invalid_grant

        OidcProperties props = new OidcProperties(null, fake.baseUrl(), fake.baseUrl(), Duration.ofSeconds(5), null, null, null, null, null);
        SsoProviders none = new SsoProviders() {
            @Override public boolean configured(String provider) { return false; }

            @Override public Optional<Credentials> credentials(String provider) { return Optional.empty(); }
        };
        OidcClient unconfigured = new OidcClient(props, new OidcDiscovery(props), none);
        assertFailed(() -> unconfigured.exchange("google", code(), "v", "n"), "credentials missing");
    }

    @Test
    void providerTimeoutIsFailed() {
        OidcClient impatient = clientWithTimeout(Duration.ofMillis(300));
        String code = code();
        fake.tokenFor(code, fake.sign(google("n").build()), Duration.ofSeconds(3));
        long start = System.nanoTime();
        assertFailed(() -> impatient.exchange("google", code, "v", "n"), "HttpTimeoutException");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void stalledTokenBodyFailsWithinTheTimeout() {
        OidcClient impatient = clientWithTimeout(Duration.ofMillis(500));
        impatient.authorizationUrl("google", "s", "n", "c");   // discovery already cached: the timeout being measured is that of the code exchange
        String code = code();
        fake.tokenWithStalledBody(code, fake.sign(google("n").build()), Duration.ofSeconds(5));
        long start = System.nanoTime();
        assertFailed(() -> impatient.exchange("google", code, "v", "n"), "HttpTimeoutException");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void stalledDiscoveryAndKeysBodiesFailWithinTheTimeout() {
        OidcProperties props = new OidcProperties(null, fake.baseUrl(), fake.baseUrl(), Duration.ofMillis(500), null, null, null, null, null);
        OidcDiscovery discovery = new OidcDiscovery(props);
        fake.stallBody(FakeOidc.GOOGLE_DISCOVERY_PATH, Duration.ofSeconds(5));
        fake.stallBody(FakeOidc.MICROSOFT_DISCOVERY_PATH, Duration.ofSeconds(5));
        long start = System.nanoTime();
        assertThatThrownBy(() -> discovery.fetch("google")).isInstanceOf(OidcDiscovery.DiscoveryException.class)
                .hasMessageContaining("HttpTimeoutException");
        assertThatThrownBy(() -> discovery.metadata("microsoft")).isInstanceOf(OidcDiscovery.DiscoveryException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));

        // JWKS: discovery cached, token served at once, the JWKS body hangs
        fake.reset();
        OidcClient impatient = new OidcClient(props, discovery, providers);
        impatient.authorizationUrl("google", "s", "n", "c");
        String code = code();
        fake.tokenFor(code, fake.sign(google("n").build()));
        fake.stallBody(FakeOidc.GOOGLE_JWKS_PATH, Duration.ofSeconds(5));
        long jwksStart = System.nanoTime();
        assertFailed(() -> impatient.exchange("google", code, "v", "n"), "id token rejected");
        assertThat(Duration.ofNanos(System.nanoTime() - jwksStart)).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void oversizedProviderResponseIsFailed() {
        String code = code();
        fake.tokenFor(code, "x".repeat(OidcHttp.MAX_BODY + 10));
        assertFailed(() -> client.exchange("google", code, "v", "n"), "token endpoint unreachable");
    }

    @Test
    void rotatedSigningKeyIsFetchedOnceAndAccepted() {
        String first = code();
        fake.tokenFor(first, fake.sign(google("n").build()));
        client.exchange("google", first, "v", "n");
        assertThat(fake.hits(FakeOidc.GOOGLE_JWKS_PATH)).isEqualTo(1);

        fake.rotateKey();
        String second = code();
        fake.tokenFor(second, fake.sign(google("n").build()));
        assertThat(client.exchange("google", second, "v", "n").subject()).isEqualTo("110169484474386276334");
        assertThat(fake.hits(FakeOidc.GOOGLE_JWKS_PATH)).isEqualTo(2);
    }

    @Test
    void cachedKeysKeepWorkingWhenTheirRefreshFails() throws Exception {
        OidcProperties props = new OidcProperties(null, fake.baseUrl(), fake.baseUrl(), Duration.ofMillis(500), null, null, null, null, null);
        OidcClient shortLived = new OidcClient(props, new OidcDiscovery(props), providers, Duration.ofSeconds(1));
        String first = code();
        fake.tokenFor(first, fake.sign(google("n").build()));
        shortLived.exchange("google", first, "v", "n");
        assertThat(fake.hits(FakeOidc.GOOGLE_JWKS_PATH)).isEqualTo(1);

        // the cached keys expire and the provider's JWKS hangs: sign-in carries on with the last good keys
        Thread.sleep(1_100);
        fake.stallBody(FakeOidc.GOOGLE_JWKS_PATH, Duration.ofSeconds(5));
        String second = code();
        fake.tokenFor(second, fake.sign(google("n").build()));
        long start = System.nanoTime();
        assertThat(shortLived.exchange("google", second, "v", "n").subject()).isEqualTo("110169484474386276334");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
        assertThat(fake.hits(FakeOidc.GOOGLE_JWKS_PATH)).isEqualTo(2);
    }

    @Test
    void microsoftTokenWithoutTenantIsFailed() {
        String code = code();
        fake.tokenFor(code, fake.sign(microsoft(TENANT, "n").claim("tid", null).build()));
        assertFailed(() -> client.exchange("microsoft", code, "v", "n"), "without a valid tid");
    }

    @Test
    void microsoftPersonalAccountSignsInUnmanaged() {
        String personal = IdentityRules.MICROSOFT_PERSONAL_TENANT;
        String code = code();
        fake.tokenFor(code, fake.sign(microsoft(personal, "n").claim("email", "Ana@Outlook.com").build()));

        VerifiedIdentity id = client.exchange("microsoft", code, "v", "n");

        assertThat(id.managed()).isFalse();
        assertThat(id.email()).isEqualTo("ana@outlook.com");
        assertThat(id.subject()).isEqualTo(personal + ":00000000-0000-0000-66f3-3332eca7ea81");
    }

    @Test
    void providerDownIsFailed() {
        fake.failWith(503);
        assertFailed(() -> client.exchange("google", code(), "v", "n"), "discovery status 503");
    }

    @Test
    void discoveryAndKeysAreCachedButFetchStaysFresh() {
        for (int i = 0; i < 3; i++) {
            String code = code();
            fake.tokenFor(code, fake.sign(google("n").build()));
            client.exchange("google", code, "v", "n");
        }
        client.authorizationUrl("google", "s", "n", "c");
        assertThat(fake.hits(FakeOidc.GOOGLE_DISCOVERY_PATH)).isEqualTo(1);
        assertThat(fake.hits(FakeOidc.GOOGLE_JWKS_PATH)).isEqualTo(1);
        assertThat(fake.hits(FakeOidc.GOOGLE_TOKEN_PATH)).isEqualTo(3);

        // the «Probar» button of the settings uses fetch: it always asks the provider
        OidcProperties props = new OidcProperties(null, fake.baseUrl(), fake.baseUrl(), Duration.ofSeconds(5), null, null, null, null, null);
        OidcDiscovery discovery = new OidcDiscovery(props);
        discovery.metadata("google");
        discovery.fetch("google");
        discovery.fetch("google");
        assertThat(fake.hits(FakeOidc.GOOGLE_DISCOVERY_PATH)).isEqualTo(4);
    }
}
