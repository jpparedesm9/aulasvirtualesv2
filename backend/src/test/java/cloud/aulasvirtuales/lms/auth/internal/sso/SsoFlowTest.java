package cloud.aulasvirtuales.lms.auth.internal.sso;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.auth.internal.TokenService;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig.Signup;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoFlow;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoPass;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Inicio en la institución, regreso central en el dominio principal y canje del pase (spec §5), contra el Google simulado de
 * {@link FakeOidc}. Cada test usa su propia IP de cliente para no compartir el contador de {@code RateLimitFilter}.
 */
class SsoFlowTest extends AbstractIntegrationTest {

    static final String CLIENT_ID = "1234567890-flow.apps.googleusercontent.com";
    static final String PLATFORM_HOST = "aulasvirtuales.cloud";
    /** Una IP de cliente distinta por test (el contador del límite es por ruta e IP y vive lo que el contexto de Spring). */
    static final AtomicInteger IPS = new AtomicInteger();

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;
    @Autowired TenantSignInStore store;
    @Autowired UserAccounts accounts;
    @Autowired SsoFlowRepository flows;
    @Autowired SsoPassRepository passes;
    @Autowired DataSource dataSource;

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

    // ------------------------------------------------------------------ ayudas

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

    /** Cuenta registrada por el administrador; devuelve {id, correo}. */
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
        String url = TenantApi.json(r, "$.authorizationUrl");
        Map<String, String> q = query(URI.create(url));
        return new Started(url, TenantApi.json(r, "$.binding"), q.get("state"), q.get("nonce"), q.get("code_challenge"));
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

    /** El regreso central; devuelve {@code redirect} (puede ser nulo). */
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

    /** El proveedor simulado canjea un code nuevo por un ID token de Google con ese correo y el nonce del flujo. */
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

    /** Inicio y regreso completos en {@code t}: un pase listo para canjear con su vínculo. */
    Pass passFor(ProvisionedTenant t, String email) {
        Started s = start(t.host(), "/inicio");
        String code = providerReturns(s, "sub-" + email, email);   // misma persona en el proveedor: mismo sub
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

    // ------------------------------------------------------------------ pruebas

    @Test
    void fullFlowIssuesSessionOnTheStartingHost() throws Exception {
        ProvisionedTenant t = tenantWithGoogle("sso-flow1", Signup.ANYONE);
        String[] maria = registered(t, "mariaflow");

        Started s = start(t.host(), "/cursos/1?tab=notas");
        assertThat(s.authorizationUrl()).startsWith(fake.baseUrl() + "/o/oauth2/v2/auth?");
        assertThat(query(URI.create(s.authorizationUrl()))).containsEntry("client_id", CLIENT_ID)
                .containsEntry("redirect_uri", "https://aulasvirtuales.cloud/sso/callback/google").containsEntry("code_challenge_method", "S256");
        // en la base solo hashes: el state y el vínculo nunca se guardan en claro
        SsoFlow stored = flows.findById(TokenService.hash(s.state())).orElseThrow();
        assertThat(stored.getBindingHash()).isEqualTo(TokenService.hash(s.binding()));
        assertThat(stored.getTenantId()).isEqualTo(t.tenantId());
        assertThat(stored.getReturnHost()).isEqualTo(t.host());
        assertThat(stored.getNextPath()).isEqualTo("/cursos/1?tab=notas");
        assertThat(stored.getExpiresAt()).isBetween(Instant.now().plusSeconds(540), Instant.now().plusSeconds(660));
        assertThat(flows.findById(s.state())).isEmpty();

        String code = providerReturns(s, "sub-maria", maria[1].toUpperCase());
        String pase = paseOf(callback(s.state(), code, null), t.host());
        // PKCE: el verificador que llega al proveedor corresponde al challenge de la URL de autorización
        assertThat(s256(fake.tokenRequest(code).get("code_verifier"))).isEqualTo(s.challenge());
        SsoPass pass = passes.findById(TokenService.hash(pase)).orElseThrow();
        assertThat(pass.getTenantId()).isEqualTo(t.tenantId());
        assertThat(pass.getUserId().toString()).isEqualTo(maria[0]);
        assertThat(pass.getExpiresAt()).isBefore(Instant.now().plusSeconds(61));

        assertSignedInAs(exchange(t.host(), pase, s.binding()), t.host(), maria[0]);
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

        // repetido
        Pass a = passFor(t, u[1]);
        assertSignedInAs(exchange(t.host(), a.pase(), a.binding()), t.host(), u[0]);
        assertInvalid(exchange(t.host(), a.pase(), a.binding()));

        // otro vínculo (otro navegador) o sin la cookie: el intento lo gasta
        Pass b = passFor(t, u[1]);
        assertInvalid(exchange(t.host(), b.pase(), "otro-navegador"));
        assertInvalid(exchange(t.host(), b.pase(), b.binding()));
        Pass noCookie = passFor(t, u[1]);
        assertInvalid(exchange(t.host(), noCookie.pase(), null));
        assertInvalid(exchange(t.host(), noCookie.pase(), noCookie.binding()));

        // otra institución: rechazado allí (y no le sirve a nadie más que a la suya)
        Pass c = passFor(t, u[1]);
        assertInvalid(exchange(other.host(), c.pase(), c.binding()));
        assertSignedInAs(exchange(t.host(), c.pase(), c.binding()), t.host(), u[0]);

        // caducado
        Pass d = passFor(t, u[1]);
        jdbc.update("UPDATE sso_pass SET expires_at = now() - interval '1 second' WHERE pass_hash = ?", TokenService.hash(d.pase()));
        assertInvalid(exchange(t.host(), d.pase(), d.binding()));

        // basura
        assertInvalid(exchange(t.host(), "pase-inventado", a.binding()));
        assertInvalid(exchange(t.host(), null, null));
    }

    @Test
    void secondStartReplacesBindingFirstReturnFails() {
        ProvisionedTenant t = tenantWithGoogle("sso-flow6", Signup.ANYONE);
        String[] u = registered(t, "dobleflow");

        Started first = start(t.host(), "/a");
        Started second = start(t.host(), "/b");   // doble clic: la cookie av_sso del navegador queda con el vínculo del segundo
        String cookie = second.binding();

        String pase1 = paseOf(callback(first.state(), providerReturns(first, "sub-doble", u[1]), null), t.host());
        assertInvalid(exchange(t.host(), pase1, cookie));
        assertInvalid(exchange(t.host(), pase1, first.binding()));   // fallo limpio: el pase ya no sirve a nadie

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

        // también si la plataforma retira sus credenciales entre el inicio y el regreso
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

        // un next que no es una ruta relativa no se guarda ni vuelve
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
        enable(t, true, Signup.ANYONE);
        for (String k : SettingKeys.AUTH_SSO) settings.clear(rootId, k);
        assertThat(startRaw(t.host(), "google", "/")).hasStatus(422).bodyJson().extractingPath("$.errors[0].reason").isEqualTo("not_enabled");
        // el inicio es de la institución; el regreso, del dominio principal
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
        flows.save(new SsoFlow(live, t.tenantId(), "google", "n", "v", t.host(), null, "b", now.plusSeconds(600)));
        flows.save(new SsoFlow(dead, t.tenantId(), "google", "n", "v", t.host(), null, "b", now.minusSeconds(1)));
        passes.save(new SsoPass(live, t.tenantId(), t.adminUserId(), "b", now.plusSeconds(60)));
        passes.save(new SsoPass(dead, t.tenantId(), t.adminUserId(), "b", now.minusSeconds(1)));

        new SsoPurgeJob(flows, passes).purge();

        assertThat(flows.findById(live)).isPresent();
        assertThat(flows.findById(dead)).isEmpty();
        assertThat(passes.findById(live)).isPresent();
        assertThat(passes.findById(dead)).isEmpty();
        flows.deleteById(live);
        passes.deleteById(live);
    }
}
