package cloud.aulasvirtuales.lms.auth.internal.sso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.auth.SsoProviders;
import cloud.aulasvirtuales.lms.auth.internal.TokenService;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig.Signup;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoFlow;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoPass;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.OidcClient;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.OidcProperties;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.SsoFlowRepository;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.SsoPassRepository;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeOidc;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TenantDomainTestData;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.TestFixtures.ProvisionedTenant;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.JWTClaimsSet;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Class: SsoFlowTest
 *
 * Start at the institution, central return on the main domain and redemption of the pass (spec §5), against the fake Google of
 * {@link FakeOidc}. Each test uses its own client IP so as not to share the {@code RateLimitFilter} counter.
 */
class SsoFlowTest extends AbstractIntegrationTest {

    static final String CLIENT_ID = "1234567890-flow.apps.googleusercontent.com";
    static final String PLATFORM_HOST = "aulasvirtuales.cloud";
    /** A different client IP per test (the limit counter is per route and IP and lives as long as the Spring context). */
    static final AtomicInteger IPS = new AtomicInteger();

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;
    @Autowired TenantSignInStore store;
    @Autowired UserAccounts accounts;
    @Autowired SsoFlowRepository flows;
    @Autowired SsoPassRepository passes;
    @Autowired DataSource dataSource;
    @Autowired Environment env;
    @Autowired TenantLookup tenants;
    @Autowired OidcClient oidc;
    @Autowired OidcProperties oidcProps;
    @Autowired SsoProviders providers;
    @Autowired SsoAccountResolver resolver;
    @Autowired TokenService tokens;

    final FakeOidc fake = FakeOidc.get();
    final JsonMapper json = JsonMapper.builder().build();
    JdbcTemplate jdbc;
    TenantDomainTestData domains;
    UUID rootId;
    String ip;

    @BeforeEach
    void setUp() {
        fake.reset();
        jdbc = new JdbcTemplate(dataSource);
        domains = new TenantDomainTestData(dataSource);
        rootId = BunnyTestSettings.rootId(dataSource);
        int n = IPS.incrementAndGet();
        ip = "198.51." + (100 + n / 250) + "." + (1 + n % 250);
        settings.update(rootId, Map.of(SettingKeys.AUTH_GOOGLE_CLIENT_ID, CLIENT_ID, SettingKeys.AUTH_GOOGLE_CLIENT_SECRET, "flow-secret-0001"));
    }

    @AfterEach
    void tearDown() {
        for (String k : SettingKeys.AUTH_SSO) settings.clear(rootId, k);
        domains.deleteAll();
        fake.reset();
    }

    // ------------------------------------------------------------------ helpers

    record Started(String authorizationUrl, String binding, String state, String nonce, String challenge) { }

    record Pass(String pase, String binding) { }

    ProvisionedTenant tenantWithGoogle(String prefix, Signup signup) {
        ProvisionedTenant t = fixtures.provision(prefix);
        enable(t, true, signup);
        return t;
    }

    void enable(ProvisionedTenant t, boolean enabled, Signup signup) {
        TenantContext.runAs(t.tenantId(), () -> store.save(new TenantSignInConfig("google", enabled, 1, signup, List.of())));
    }

    /** Account registered by the administrator; returns {id, email}. */
    String[] registered(ProvisionedTenant t, String username) {
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String id = api.createUser(admin, username);
        return new String[] {id, username + "@" + t.host().split("\\.")[0] + ".test"};
    }

    String body(Map<String, ?> values) { return json.writeValueAsString(values); }

    MvcTestResult startRaw(String host, String provider, String next) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("provider", provider);
        b.put("next", next);
        return mvc.post().uri("/api/auth/sso/start").header("Host", host).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON).content(body(b)).exchange();
    }

    Started start(String host, String next) {
        MvcTestResult r = startRaw(host, "google", next);
        assertThat(r).hasStatusOk();
        return started(TenantApi.json(r, "$.authorizationUrl"), TenantApi.json(r, "$.binding"));
    }

    /** Start asking for a given {@code client} value (the mobile app sends {@code app}). */
    Started startApp(String host, String next, String client) {
        MvcTestResult r = mvc.post().uri("/api/auth/sso/start").header("Host", host).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(Map.of("provider", "google", "next", next, "client", client))).exchange();
        assertThat(r).hasStatusOk();
        return started(TenantApi.json(r, "$.authorizationUrl"), TenantApi.json(r, "$.binding"));
    }

    static Started started(String url, String binding) {
        Map<String, String> q = query(URI.create(url));
        return new Started(url, binding, q.get("state"), q.get("nonce"), q.get("code_challenge"));
    }

    /** An SsoService with the real beans except the given properties and resolver (to test branches without another Spring context). */
    SsoService serviceWith(OidcProperties p, SsoAccountResolver r) {
        return new SsoService(oidc, p, providers, store, r, flows, passes, tenants, accounts, tokens);
    }

    Started startWith(SsoService svc, ProvisionedTenant t, String next) {
        SsoService.Started s = TenantContext.runAs(t.tenantId(), () -> svc.start("google", next, t.host()));
        return started(s.authorizationUrl(), s.binding());
    }

    String adminOf(ProvisionedTenant t) { return new TenantApi(mvc, t.host()).login(t.adminEmail(), t.adminPassword()); }

    Instant lastLoginOf(ProvisionedTenant t, String userId) {
        return TenantContext.runAs(t.tenantId(), () -> accounts.findById(UUID.fromString(userId)).orElseThrow().lastLoginAt());
    }

    /** Changes the institution's status as superuser (the application role does not write that table) and evicts the cache. */
    void tenantStatus(ProvisionedTenant t, String status) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            new JdbcTemplate(ds).update("UPDATE tenant SET status = ? WHERE id = ?", status, t.tenantId());
        } finally {
            ds.destroy();
        }
        tenants.evict(t.tenantId());
    }

    MvcTestResult callbackRaw(String host, String provider, String state, String code, String error) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("provider", provider);
        b.put("state", state);
        b.put("code", code);
        b.put("error", error);
        return mvc.post().uri("/api/public/sso/callback").header("Host", host).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON).content(body(b)).exchange();
    }

    /** The central return; returns {@code redirect} (it may be null). */
    String callback(String state, String code, String error) {
        MvcTestResult r = callbackRaw(PLATFORM_HOST, "google", state, code, error);
        assertThat(r).hasStatusOk();
        return JsonPath.read(TenantApi.body(r), "$.redirect");
    }

    MvcTestResult exchange(String host, String pase, String binding) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("pase", pase);
        b.put("binding", binding);
        return mvc.post().uri("/api/auth/sso/exchange").header("Host", host).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON).content(body(b)).exchange();
    }

    /** The fake provider exchanges a new code for a Google ID token with that email and the flow's nonce. */
    String providerReturns(Started s, String subject, String email) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(fake.baseUrl()).audience(CLIENT_ID).subject(subject)
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(600))).claim("nonce", s.nonce())
                .claim("email", email).claim("email_verified", true).claim("name", "Persona " + subject).build();
        String code = "code-" + UUID.randomUUID();
        fake.tokenFor(code, fake.sign(claims));
        return code;
    }

    String paseOf(String redirect, String host) {
        assertThat(redirect).startsWith("https://" + host + "/bff/sso/finish?pase=");
        return redirect.substring(redirect.indexOf("pase=") + 5);
    }

    /** Full start and return at {@code t}: a pass ready to be redeemed with its binding. */
    Pass passFor(ProvisionedTenant t, String email) {
        Started s = start(t.host(), "/inicio");
        String code = providerReturns(s, "sub-" + email, email);   // same person at the provider: same sub
        return new Pass(paseOf(callback(s.state(), code, null), t.host()), s.binding());
    }

    static Map<String, String> query(URI uri) {
        Map<String, String> out = new HashMap<>();
        for (String pair : uri.getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    static String s256(String verifier) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
    }

    void assertSignedInAs(MvcTestResult exchanged, String host, String userId) {
        assertThat(exchanged).hasStatusOk();
        assertThat(exchanged).bodyJson().extractingPath("$.tokenType").isEqualTo("Bearer");
        assertThat((String) TenantApi.json(exchanged, "$.refreshToken")).isNotBlank();
        String access = TenantApi.json(exchanged, "$.accessToken");
        MvcTestResult me = new TenantApi(mvc, host).get(access, "/api/auth/me");
        assertThat(me).hasStatusOk().bodyJson().extractingPath("$.id").isEqualTo(userId);
    }

    void assertInvalid(MvcTestResult r) {
        assertThat(r).hasStatus(401).bodyJson().extractingPath("$.code").isEqualTo("INVALID_CREDENTIALS");
    }

    // ------------------------------------------------------------------ tests

    @Test
    void fullFlowIssuesSessionOnTheStartingHost() throws Exception {
        ProvisionedTenant t = tenantWithGoogle("sso-flow1", Signup.ANYONE);
        String[] maria = registered(t, "mariaflow");

        Started s = start(t.host(), "/cursos/1?tab=notas");
        assertThat(s.authorizationUrl()).startsWith(fake.baseUrl() + "/o/oauth2/v2/auth?");
        assertThat(query(URI.create(s.authorizationUrl()))).containsEntry("client_id", CLIENT_ID)
                .containsEntry("redirect_uri", "https://aulasvirtuales.cloud/sso/callback/google").containsEntry("code_challenge_method", "S256");
        // only hashes in the database: the state and the binding are never stored in the clear
        SsoFlow stored = flows.findById(TokenService.hash(s.state())).orElseThrow();
        assertThat(stored.getBindingHash()).isEqualTo(TokenService.hash(s.binding()));
        assertThat(stored.getTenantId()).isEqualTo(t.tenantId());
        assertThat(stored.getReturnHost()).isEqualTo(t.host());
        assertThat(stored.getNextPath()).isEqualTo("/cursos/1?tab=notas");
        assertThat(stored.getExpiresAt()).isBetween(Instant.now().plusSeconds(540), Instant.now().plusSeconds(660));
        assertThat(flows.findById(s.state())).isEmpty();

        String code = providerReturns(s, "sub-maria", maria[1].toUpperCase());
        String pase = paseOf(callback(s.state(), code, null), t.host());
        // PKCE: the verifier that reaches the provider matches the challenge of the authorization URL
        assertThat(s256(fake.tokenRequest(code).get("code_verifier"))).isEqualTo(s.challenge());
        SsoPass pass = passes.findById(TokenService.hash(pase)).orElseThrow();
        assertThat(pass.getTenantId()).isEqualTo(t.tenantId());
        assertThat(pass.getUserId().toString()).isEqualTo(maria[0]);
        assertThat(pass.getExpiresAt()).isBefore(Instant.now().plusSeconds(61));

        assertThat(lastLoginOf(t, maria[0])).as("el regreso no anota el ingreso").isNull();

        assertSignedInAs(exchange(t.host(), pase, s.binding()), t.host(), maria[0]);
        assertThat(lastLoginOf(t, maria[0])).as("el canje sí").isNotNull();
    }

    @Test
    void fullFlowOnVerifiedCustomDomain() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow2", Signup.ANYONE);
        String custom = TenantDomainTestData.randomHost("sso");
        domains.insert(t.tenantId(), custom, "CUSTOM", "VERIFIED");
        String[] ana = registered(t, "anaflow");

        Started s = start(custom.toUpperCase() + ":443", "/");
        String pase = paseOf(callback(s.state(), providerReturns(s, "sub-ana", ana[1]), null), custom);

        assertSignedInAs(exchange(custom, pase, s.binding()), custom, ana[0]);
    }

    @Test
    void stateIsSingleUse() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow3", Signup.ANYONE);
        String[] u = registered(t, "unousoflow");
        Started s = start(t.host(), "/inicio");

        String first = callback(s.state(), providerReturns(s, "sub-uno", u[1]), null);
        paseOf(first, t.host());
        String again = callback(s.state(), providerReturns(s, "sub-uno", u[1]), null);
        assertThat(again).isNull();
        assertThat(callback("state-que-nadie-emitio", "code-x", null)).isNull();
        assertThat(callback(null, "code-x", null)).isNull();
    }

    @Test
    void expiredFlowEndsInFailed() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow4", Signup.ANYONE);
        String[] u = registered(t, "caducoflow");
        Started s = start(t.host(), "/cursos/7");
        jdbc.update("UPDATE sso_flow SET expires_at = now() - interval '1 minute' WHERE state_hash = ?", TokenService.hash(s.state()));
        String code = providerReturns(s, "sub-caduco", u[1]);

        assertThat(callback(s.state(), code, null)).isEqualTo("https://" + t.host() + "/login?sso_error=failed&next=%2Fcursos%2F7");
        assertThat(fake.tokenRequest(code)).as("el code de un flujo caducado nunca se canjea").isNull();
        assertThat(callback(s.state(), code, null)).as("y el flujo ya no existe").isNull();
    }

    @Test
    void passIsSingleUseBoundToBrowserAndTenant() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow5", Signup.ANYONE);
        ProvisionedTenant other = tenantWithGoogle("sso-flow5b", Signup.ANYONE);
        String[] u = registered(t, "paseflow");

        // replayed
        Pass a = passFor(t, u[1]);
        assertSignedInAs(exchange(t.host(), a.pase(), a.binding()), t.host(), u[0]);
        assertInvalid(exchange(t.host(), a.pase(), a.binding()));

        // another binding (another browser) or no cookie: the attempt spends the pass
        Pass b = passFor(t, u[1]);
        assertInvalid(exchange(t.host(), b.pase(), "otro-navegador"));
        assertInvalid(exchange(t.host(), b.pase(), b.binding()));
        Pass noCookie = passFor(t, u[1]);
        assertInvalid(exchange(t.host(), noCookie.pase(), null));
        assertInvalid(exchange(t.host(), noCookie.pase(), noCookie.binding()));

        // another institution: rejected there (and it is of use to nobody but its own)
        Pass c = passFor(t, u[1]);
        assertInvalid(exchange(other.host(), c.pase(), c.binding()));
        assertSignedInAs(exchange(t.host(), c.pase(), c.binding()), t.host(), u[0]);

        // expired
        Pass d = passFor(t, u[1]);
        jdbc.update("UPDATE sso_pass SET expires_at = now() - interval '1 second' WHERE pass_hash = ?", TokenService.hash(d.pase()));
        assertInvalid(exchange(t.host(), d.pase(), d.binding()));

        // garbage
        assertInvalid(exchange(t.host(), "pase-inventado", a.binding()));
        assertInvalid(exchange(t.host(), null, null));
    }

    @Test
    void secondStartReplacesBindingFirstReturnFails() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow6", Signup.ANYONE);
        String[] u = registered(t, "dobleflow");

        Started first = start(t.host(), "/a");
        Started second = start(t.host(), "/b");   // double click: the browser's av_sso cookie ends up with the second binding
        String cookie = second.binding();

        String pase1 = paseOf(callback(first.state(), providerReturns(first, "sub-doble", u[1]), null), t.host());
        assertInvalid(exchange(t.host(), pase1, cookie));
        assertInvalid(exchange(t.host(), pase1, first.binding()));   // clean failure: the pass is no longer of use to anyone

        String pase2 = paseOf(callback(second.state(), providerReturns(second, "sub-doble", u[1]), null), t.host());
        assertSignedInAs(exchange(t.host(), pase2, cookie), t.host(), u[0]);
    }

    @Test
    void providerDisabledBetweenStartAndReturnGivesNotEnabled() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow7", Signup.ANYONE);
        String email = "nueva-" + UUID.randomUUID().toString().substring(0, 6) + "@gmail.com";

        Started s = start(t.host(), "/inicio");
        enable(t, false, Signup.ANYONE);
        String code = providerReturns(s, "sub-nueva", email);
        assertThat(callback(s.state(), code, null)).isEqualTo("https://" + t.host() + "/login?sso_error=not_enabled&next=%2Finicio");
        assertThat(fake.tokenRequest(code)).isNull();
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.findByEmail(email))).as("sin crear cuenta").isEmpty();

        // also if the platform withdraws its credentials between the start and the return
        enable(t, true, Signup.ANYONE);
        Started s2 = start(t.host(), null);
        for (String k : SettingKeys.AUTH_SSO) settings.clear(rootId, k);
        assertThat(callback(s2.state(), providerReturns(s2, "sub-nueva", email), null))
                .isEqualTo("https://" + t.host() + "/login?sso_error=not_enabled");
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.findByEmail(email))).isEmpty();
    }

    @Test
    void accessDeniedGivesCancelled() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow8", Signup.ANYONE);

        Started s = start(t.host(), null);
        assertThat(callback(s.state(), null, "access_denied")).isEqualTo("https://" + t.host() + "/login?sso_error=cancelled");
        Started s2 = start(t.host(), null);
        assertThat(callback(s2.state(), null, "consent_required")).isEqualTo("https://" + t.host() + "/login?sso_error=failed");
        Started s3 = start(t.host(), null);
        assertThat(callback(s3.state(), null, null)).as("sin code ni error").isEqualTo("https://" + t.host() + "/login?sso_error=failed");
        Started s4 = start(t.host(), null);
        assertThat(callback(s4.state(), "code-que-el-proveedor-rechaza", null)).isEqualTo("https://" + t.host() + "/login?sso_error=failed");
    }

    @Test
    void nextIsPreservedOnErrors() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow9", Signup.NONE);

        Started s = start(t.host(), "/cursos/42?tab=notas&x=1");
        String code = providerReturns(s, "sub-desconocida", "nadie-" + UUID.randomUUID().toString().substring(0, 6) + "@gmail.com");
        assertThat(callback(s.state(), code, null))
                .isEqualTo("https://" + t.host() + "/login?sso_error=not_registered&next=%2Fcursos%2F42%3Ftab%3Dnotas%26x%3D1");

        // a next that is not a relative path is neither stored nor sent back
        for (String evil : new String[] {"//evil.com", "https://evil.com", "/\\evil", "/\tevil", "evil", " /x"}) {
            Started bad = start(t.host(), evil);
            assertThat(flows.findById(TokenService.hash(bad.state())).orElseThrow().getNextPath()).as(evil).isNull();
            assertThat(callback(bad.state(), null, "access_denied")).as(evil).isEqualTo("https://" + t.host() + "/login?sso_error=cancelled");
        }
    }

    @Test
    void startRefusesAProviderThatIsNotAvailable() {
        ProvisionedTenant t = fixtures.provision("sso-flow10");
        assertThat(startRaw(t.host(), "google", "/")).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("not_enabled");
        assertThat(startRaw(t.host(), "github", "/")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(startRaw(t.host(), "github", "/")).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("not_enabled");
        enable(t, true, Signup.ANYONE);
        for (String k : SettingKeys.AUTH_SSO) settings.clear(rootId, k);
        assertThat(startRaw(t.host(), "google", "/")).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("not_enabled");
        // the start belongs to the institution; the return, to the main domain
        assertThat(startRaw(PLATFORM_HOST, "google", "/")).hasStatus(404);
        assertThat(callbackRaw(t.host(), "google", "x", "y", null)).hasStatus(404);
        assertThat(exchange(PLATFORM_HOST, "x", "y")).hasStatus(401);
    }

    @Test
    void rateLimitsApply() {
        ProvisionedTenant t = fixtures.provision("sso-flow11");
        for (int i = 0; i < 60; i++) assertThat(startRaw(t.host(), "google", "/")).hasStatus(422);
        assertThat(startRaw(t.host(), "google", "/")).hasStatus(429);

        for (int i = 0; i < 60; i++) assertThat(callbackRaw(PLATFORM_HOST, "google", "s-" + i, "c", null)).hasStatusOk();
        assertThat(callbackRaw(PLATFORM_HOST, "google", "s", "c", null)).hasStatus(429);

        for (int i = 0; i < 60; i++) assertThat(exchange(t.host(), "p-" + i, "b")).hasStatus(401);
        assertThat(exchange(t.host(), "p", "b")).hasStatus(429);
    }

    @Test
    void purgeJobDeletesOnlyExpiredFlowsAndPasses() {
        ProvisionedTenant t = fixtures.provision("sso-flow12");
        Instant now = Instant.now();
        String live = "live-" + UUID.randomUUID(), dead = "dead-" + UUID.randomUUID();
        flows.save(new SsoFlow(live, t.tenantId(), "google", "n", "v", t.host(), null, "b", now.plusSeconds(600), "web"));
        flows.save(new SsoFlow(dead, t.tenantId(), "google", "n", "v", t.host(), null, "b", now.minusSeconds(1), "web"));
        passes.save(new SsoPass(live, t.tenantId(), t.adminUserId(), "b", now.plusSeconds(60)));
        passes.save(new SsoPass(dead, t.tenantId(), t.adminUserId(), "b", now.minusSeconds(1)));

        try {
            new SsoPurgeJob(flows, passes).purge();

            assertThat(flows.findById(live)).isPresent();
            assertThat(flows.findById(dead)).isEmpty();
            assertThat(passes.findById(live)).isPresent();
            assertThat(passes.findById(dead)).isEmpty();
        } finally {
            flows.deleteById(live);
            passes.deleteById(live);
        }
    }

    @Test
    void returnSchemeAndPortAreConfigurable() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow13", Signup.ANYONE);
        String[] u = registered(t, "puertoflow");
        assertThat(oidcProps.returnOrigin(t.host())).as("por defecto").isEqualTo("https://" + t.host());
        OidcProperties dev = new OidcProperties(oidcProps.callbackBaseUrl(), oidcProps.googleIssuer(), oidcProps.microsoftAuthority(),
                oidcProps.timeout(), oidcProps.flowTtl(), oidcProps.passTtl(), "http", "3000", null);
        SsoService svc = serviceWith(dev, resolver);

        Started ok = startWith(svc, t, "/x");
        String redirect = svc.callback("google", ok.state(), providerReturns(ok, "sub-" + u[1], u[1]), null);
        assertThat(redirect).startsWith("http://" + t.host() + ":3000/bff/sso/finish?pase=");
        assertSignedInAs(exchange(t.host(), redirect.substring(redirect.indexOf("pase=") + 5), ok.binding()), t.host(), u[0]);

        Started ko = startWith(svc, t, "/x");
        assertThat(svc.callback("google", ko.state(), null, "access_denied")).isEqualTo("http://" + t.host() + ":3000/login?sso_error=cancelled&next=%2Fx");

        for (String[] bad : new String[][] {{"ftp", ""}, {"https", "0"}, {"https", "70000"}, {"https", "80a"}}) {
            assertThatThrownBy(() -> new OidcProperties(null, null, null, null, null, null, bad[0], bad[1], null)).as(String.join(",", bad))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void appReturnSchemeMustBeACustomScheme() {
        assertThat(oidcProps.appReturn("error=failed")).as("default").isEqualTo("aulasvirtuales://sso?error=failed");
        for (String bad : new String[] {"http", "https", "HTTPS", "Aulas", "1app", "app://evil.com", "my app"}) {
            assertThatThrownBy(() -> new OidcProperties(null, null, null, null, null, null, null, null, bad)).as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void returnHostThatStoppedBeingVerifiedFallsBackToThePrimaryHost() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow14", Signup.ANYONE);
        String custom = TenantDomainTestData.randomHost("sso");
        domains.insert(t.tenantId(), custom, "CUSTOM", "VERIFIED");
        String[] u = registered(t, "dominioflow");
        String primary = tenants.byId(t.tenantId()).orElseThrow().primaryHostname();
        assertThat(primary).isNotEqualTo(custom);

        Started s = start(custom, "/");
        domains.deleteAll();   // the custom domain stops being verified during the flow
        tenants.evict(t.tenantId());

        String pase = paseOf(callback(s.state(), providerReturns(s, "sub-" + u[1], u[1]), null), primary);
        assertThat(pase).isNotBlank();
        Started s2 = start(t.host(), "/y");
        jdbc.update("UPDATE sso_flow SET return_host = ? WHERE state_hash = ?", custom, TokenService.hash(s2.state()));
        assertThat(callback(s2.state(), null, "access_denied")).isEqualTo("https://" + primary + "/login?sso_error=cancelled&next=%2Fy");
    }

    @Test
    void institutionNoLongerActiveAtReturnGivesFailed() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow15", Signup.ANYONE);
        String email = "nueva-" + UUID.randomUUID().toString().substring(0, 6) + "@gmail.com";
        Started s = start(t.host(), "/z");
        String code = providerReturns(s, "sub-suspendida", email);
        tenantStatus(t, "SUSPENDED");
        try {
            assertThat(callback(s.state(), code, null)).isEqualTo("https://" + t.host() + "/login?sso_error=failed&next=%2Fz");
            assertThat(fake.tokenRequest(code)).isNull();
        } finally {
            tenantStatus(t, "ACTIVE");
        }
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.findByEmail(email))).as("sin crear cuenta").isEmpty();
    }

    @Test
    void appFlowReturnsThroughTheAppScheme() {
        ProvisionedTenant t = tenantWithGoogle("sso-app1", Signup.ANYONE);
        String[] u = registered(t, "appflow");
        Started s = startApp(t.host(), "/ignored", "app");
        SsoFlow stored = flows.findById(TokenService.hash(s.state())).orElseThrow();
        assertThat(stored.getClient()).isEqualTo("app");
        assertThat(stored.getNextPath()).isNull();

        String redirect = callback(s.state(), providerReturns(s, "sub-" + u[1], u[1]), null);

        assertThat(redirect).startsWith("aulasvirtuales://sso?pase=");
        assertSignedInAs(exchange(t.host(), redirect.substring(redirect.indexOf("pase=") + 5), s.binding()), t.host(), u[0]);
    }

    @Test
    void appFlowReportsErrorsThroughTheAppScheme() {
        ProvisionedTenant t = tenantWithGoogle("sso-app2", Signup.ANYONE);
        Started cancelled = startApp(t.host(), "/", "app");
        assertThat(callback(cancelled.state(), null, "access_denied")).isEqualTo("aulasvirtuales://sso?error=cancelled");

        Started gone = startApp(t.host(), "/", "app");
        tenantStatus(t, "SUSPENDED");
        try {
            assertThat(callback(gone.state(), "any-code", null)).isEqualTo("aulasvirtuales://sso?error=failed");
        } finally {
            tenantStatus(t, "ACTIVE");
        }
    }

    @Test
    void anyOtherClientValueStaysOnTheWeb() {
        ProvisionedTenant t = tenantWithGoogle("sso-app3", Signup.ANYONE);
        Started s = startApp(t.host(), "/y", "ios");
        assertThat(callback(s.state(), null, "access_denied"))
                .isEqualTo("https://" + t.host() + "/login?sso_error=cancelled&next=%2Fy");
    }

    @Test
    void accountSuspendedBetweenReturnAndExchangeIsRejected() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow16", Signup.ANYONE);
        String[] u = registered(t, "suspflow");
        Pass p = passFor(t, u[1]);
        assertThat(new TenantApi(mvc, t.host()).patch(adminOf(t), "/api/tenant/users/" + u[0], "{\"status\":\"SUSPENDED\"}")).hasStatusOk();

        assertInvalid(exchange(t.host(), p.pase(), p.binding()));
        assertThat(lastLoginOf(t, u[0])).isNull();
    }

    @Test
    void unexpectedErrorAtReturnEndsInFailed() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow17", Signup.ANYONE);
        SsoAccountResolver broken = mock(SsoAccountResolver.class);
        when(broken.resolve(any(), any(), any())).thenThrow(new IllegalStateException("boom"));
        SsoService svc = serviceWith(oidcProps, broken);

        Started s = startWith(svc, t, "/w");
        String code = providerReturns(s, "sub-boom", "boom@gmail.com");
        assertThat(svc.callback("google", s.state(), code, null)).isEqualTo("https://" + t.host() + "/login?sso_error=failed&next=%2Fw");
        assertThat(fake.tokenRequest(code)).as("falló después del canje del code, al resolver la cuenta").isNotNull();
    }
}
