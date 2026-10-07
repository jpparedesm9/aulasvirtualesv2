package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class AuthFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired UserAccounts accounts;
    @Autowired JwtKeys jwtKeys;

    TestFixtures.ProvisionedTenant a;
    TestFixtures.ProvisionedTenant b;

    @BeforeEach
    void seed() {
        a = fixtures.provision("auth-a");
        b = fixtures.provision("auth-b");
    }

    private MvcTestResult login(String host, String login, String password) {
        return mvc.post().uri("/api/auth/login").header("Host", host)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange();
    }

    private static String json(MvcTestResult r, String path) {
        try {
            return JsonPath.read(r.getResponse().getContentAsString(), path).toString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void loginReturnsTokensAndMeWorksOnlyOnSameTenantHost() {
        MvcTestResult r = login(a.host(), a.adminEmail(), a.adminPassword());
        assertThat(r).hasStatusOk();
        String access = json(r, "$.accessToken");
        assertThat(mvc.get().uri("/api/auth/me").header("Host", a.host()).header("Authorization", "Bearer " + access))
                .hasStatusOk().bodyJson().extractingPath("$.email").isEqualTo(a.adminEmail());
        // Review Focus 2: token del tenant A contra host del tenant B → 401
        assertThat(mvc.get().uri("/api/auth/me").header("Host", b.host()).header("Authorization", "Bearer " + access))
                .hasStatus(401);
    }

    @Test
    void wrongPasswordIs401AndLocksAfterFiveAttempts() {
        for (int i = 0; i < 5; i++) {
            assertThat(login(a.host(), a.adminEmail(), "mala")).hasStatus(401);
        }
        assertThat(login(a.host(), a.adminEmail(), a.adminPassword())).hasStatus(423)
                .bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_LOCKED");
    }

    @Test
    void unknownUserIs401WithSameCodeAsWrongPassword() {
        MvcTestResult unknown = login(a.host(), "nadie@" + a.slug() + ".test", "x");
        MvcTestResult wrong = login(a.host(), a.adminEmail(), "x");
        assertThat(unknown).hasStatus(401);
        assertThat(json(unknown, "$.code")).isEqualTo(json(wrong, "$.code"));
    }

    @Test
    void refreshRotatesAndReuseRevokesFamily() {
        MvcTestResult r = login(a.host(), a.adminEmail(), a.adminPassword());
        String refresh1 = json(r, "$.refreshToken");

        MvcTestResult r2 = mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh1 + "\"}").exchange();
        assertThat(r2).hasStatusOk();
        String refresh2 = json(r2, "$.refreshToken");
        assertThat(refresh2).isNotEqualTo(refresh1);

        // Review Focus 3: reutilizar el token ya rotado revoca toda la familia
        assertThat(mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh1 + "\"}"))
                .hasStatus(401);
        assertThat(mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh2 + "\"}"))
                .hasStatus(401);
    }

    @Test
    void logoutRevokesRefreshToken() {
        MvcTestResult r = login(a.host(), a.adminEmail(), a.adminPassword());
        String access = json(r, "$.accessToken");
        String refresh = json(r, "$.refreshToken");
        assertThat(mvc.post().uri("/api/auth/logout").header("Host", a.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh + "\"}")).hasStatus(204);
        assertThat(mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh + "\"}")).hasStatus(401);
    }

    @Test
    void platformAdminLogsInOnPlatformHostAndUserTokenCannotUsePlatformApi() {
        MvcTestResult p = login("aulasvirtuales.cloud", "root@aulasvirtuales.cloud", "RootPassw0rd!");
        assertThat(p).hasStatusOk();
        String platformToken = json(p, "$.accessToken");
        assertThat(mvc.get().uri("/api/auth/me").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + platformToken))
                .hasStatusOk().bodyJson().extractingPath("$.kind").isEqualTo("PLATFORM");

        String userToken = json(login(a.host(), a.adminEmail(), a.adminPassword()), "$.accessToken");
        assertThat(mvc.get().uri("/api/auth/me").header("Host", "aulasvirtuales.cloud").header("Authorization", "Bearer " + userToken))
                .hasStatus(401);   // tid ≠ plataforma
    }

    @Test
    void jwksAndAuthMethodsArePublic() {
        assertThat(mvc.get().uri("/.well-known/jwks.json").header("Host", a.host()))
                .hasStatusOk().bodyJson().extractingPath("$.keys[0].kty").isEqualTo("RSA");
        assertThat(mvc.get().uri("/api/public/auth-methods").header("Host", a.host()))
                .hasStatusOk().bodyJson().extractingPath("$.methods[0]").isEqualTo("local");
    }

    @Test
    void protectedEndpointWithoutTokenIs401Problem() {
        assertThat(mvc.get().uri("/api/auth/me").header("Host", a.host()))
                .hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("UNAUTHORIZED");
    }

    @Test
    void methodSecurityDenialIs403ProblemForUserWithoutCapabilityAndOkForAdmin() {
        String plainEmail = "plain@" + a.slug() + ".test";
        TenantContext.runAs(a.tenantId(), () -> accounts.create(
                new NewUser("plain", plainEmail, "Plain User", "PlainClave123", "es")));
        String plainToken = json(login(a.host(), plainEmail, "PlainClave123"), "$.accessToken");
        String adminToken = json(login(a.host(), a.adminEmail(), a.adminPassword()), "$.accessToken");

        assertThat(mvc.get().uri("/api/probe/guarded").header("Host", a.host())
                .header("Authorization", "Bearer " + plainToken))
                .hasStatus(403).bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");
        assertThat(mvc.get().uri("/api/probe/guarded").header("Host", a.host())
                .header("Authorization", "Bearer " + adminToken)).hasStatusOk();
    }

    private MvcTestResult refresh(String host, String refreshToken) {
        return mvc.post().uri("/api/auth/refresh").header("Host", host)
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refreshToken + "\"}").exchange();
    }

    @Test
    void concurrentRefreshWithSameTokenYieldsExactlyOneSuccessAndRevokesFamily() throws Exception {
        String refresh1 = json(login(a.host(), a.adminEmail(), a.adminPassword()), "$.refreshToken");
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcTestResult>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> { start.await(); return refresh(a.host(), refresh1); }));
        }
        start.countDown();
        List<MvcTestResult> results = new ArrayList<>();
        for (Future<MvcTestResult> f : futures) results.add(f.get());
        pool.shutdown();

        List<MvcTestResult> ok = results.stream().filter(r -> r.getResponse().getStatus() == 200).toList();
        assertThat(ok).hasSize(1);
        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 401)).hasSize(n - 1);
        // el perdedor trata la carrera como reutilización: la familia entera queda revocada, también el token del ganador
        assertThat(refresh(a.host(), json(ok.get(0), "$.refreshToken"))).hasStatus(401);
    }

    @Test
    void invalidAuthorizationHeaderDoesNotBreakPublicRefresh() {
        String refresh = json(login(a.host(), a.adminEmail(), a.adminPassword()), "$.refreshToken");
        assertThat(mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .header("Authorization", "Bearer garbage")
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refresh + "\"}"))
                .hasStatusOk();
    }

    @Test
    void tokenWithDifferentIssuerIs401() {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("https://evil.example")
                .subject(a.adminUserId().toString())
                .issuedAt(now).expiresAt(now.plusSeconds(300)).id(UUID.randomUUID().toString())
                .claim("tid", a.tenantId().toString()).claim("kind", "user").claim("locale", "es").build();
        String token = jwtKeys.encoder().encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).keyId(jwtKeys.keyId()).build(), claims)).getTokenValue();
        assertThat(mvc.get().uri("/api/auth/me").header("Host", a.host()).header("Authorization", "Bearer " + token))
                .hasStatus(401);
    }

    @Test
    void tamperedSignatureIs401() {
        String token = json(login(a.host(), a.adminEmail(), a.adminPassword()), "$.accessToken");
        int sig = token.lastIndexOf('.') + 1;
        int pos = sig + 20;
        char swapped = token.charAt(pos) == 'A' ? 'B' : 'A';
        String tampered = token.substring(0, pos) + swapped + token.substring(pos + 1);
        assertThat(mvc.get().uri("/api/auth/me").header("Host", a.host()).header("Authorization", "Bearer " + tampered))
                .hasStatus(401);
    }

    @Test
    void platformTokenOnTenantHostIs401() {
        String platformToken = json(login("aulasvirtuales.cloud", "root@aulasvirtuales.cloud", "RootPassw0rd!"), "$.accessToken");
        assertThat(mvc.get().uri("/api/auth/me").header("Host", a.host()).header("Authorization", "Bearer " + platformToken))
                .hasStatus(401);
    }

    @Test
    void userTokenOnPlatformApiIs401() {
        String userToken = json(login(a.host(), a.adminEmail(), a.adminPassword()), "$.accessToken");
        assertThat(mvc.get().uri("/api/platform/tenants").header("Host", "aulasvirtuales.cloud")
                .header("Authorization", "Bearer " + userToken)).hasStatus(401);
    }

    @Test
    void suspendedUserLoginIs403AccountSuspended() {
        String email = "susp@" + a.slug() + ".test";
        TenantContext.runAs(a.tenantId(), () -> {
            UserAccount u = accounts.create(new NewUser("susp", email, "Susp User", "SuspClave123", "es"));
            accounts.update(u.id(), u.displayName(), u.locale(), u.timezone(), UserAccount.UserStatusView.SUSPENDED);
        });
        assertThat(login(a.host(), email, "SuspClave123")).hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_SUSPENDED");
    }

    @Test
    void pendingUserLoginIs403() {
        String email = "pend@" + a.slug() + ".test";
        TenantContext.runAs(a.tenantId(), () -> {
            UserAccount u = accounts.create(new NewUser("pend", email, "Pend User", "PendClave123", "es"));
            accounts.update(u.id(), u.displayName(), u.locale(), u.timezone(), UserAccount.UserStatusView.PENDING);
        });
        assertThat(login(a.host(), email, "PendClave123")).hasStatus(403)
                .bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_SUSPENDED");
    }

    @Test
    void passwordResetRequestIsRateLimitedPerIp() {
        // límite 5/min en perfil test; IP propia para no interferir con otros tests
        int tooMany = 0;
        for (int i = 0; i < 8; i++) {
            MvcTestResult r = mvc.post().uri("/api/auth/password-reset/request").header("Host", a.host())
                    .header("X-Forwarded-For", "203.0.113.9")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"email\":\"nadie@" + a.slug() + ".test\"}").exchange();
            if (r.getResponse().getStatus() == 429) tooMany++;
        }
        assertThat(tooMany).isEqualTo(3);
    }
}
