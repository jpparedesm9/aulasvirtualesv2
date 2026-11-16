package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.HashProbe;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

class PasswordResetFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired RecordingEmailSender mails;
    @Autowired TransactionTemplate tx;
    @PersistenceContext EntityManager em;

    private static final AtomicInteger IPS = new AtomicInteger();

    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("pwd"); mails.clear(); }

    private int login(String password) {
        return mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), password)).exchange()
                .getResponse().getStatus();
    }

    private String accessToken(String password) throws Exception {
        String body = mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), password)).exchange()
                .getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    /** El límite de /request es por IP (5/min); cada llamada usa una IP propia para no interferir entre tests. */
    private int requestReset(String email) {
        return mvc.post().uri("/api/auth/password-reset/request").header("Host", t.host())
                .header("X-Forwarded-For", "198.51.100." + (IPS.incrementAndGet() % 250 + 1))
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email + "\"}").exchange()
                .getResponse().getStatus();
    }

    private String lastTokenFromMail() {
        var mail = mails.sent().get(mails.sent().size() - 1);
        Matcher m = Pattern.compile("token=([A-Za-z0-9_-]+)").matcher(mail.body());
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private int confirm(String token, String newPassword) {
        return mvc.post().uri("/api/auth/password-reset/confirm").header("Host", t.host())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, newPassword)).exchange()
                .getResponse().getStatus();
    }

    private String refreshTokenOf(String password) throws Exception {
        String body = mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), password)).exchange()
                .getResponse().getContentAsString();
        return JsonPath.read(body, "$.refreshToken");
    }

    private int refresh(String refreshToken) {
        return mvc.post().uri("/api/auth/refresh").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}").exchange().getResponse().getStatus();
    }

    @Test
    void requestSendsLocalizedMailAndConfirmChangesPassword() {
        assertThat(mvc.post().uri("/api/auth/password-reset/request").header("Host", t.host())
                .header("Accept-Language", "en").header("X-Forwarded-For", "198.51.100.250").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + t.adminEmail() + "\"}")).hasStatus(202);
        assertThat(mails.sent()).hasSize(1);
        var mail = mails.sent().get(0);
        assertThat(mail.subject()).startsWith("Reset your password");
        Matcher m = Pattern.compile("https://" + Pattern.quote(t.host()) + "/reset-password\\?token=([A-Za-z0-9_-]+)").matcher(mail.body());
        assertThat(m.find()).isTrue();
        String token = m.group(1);

        assertThat(mvc.post().uri("/api/auth/password-reset/confirm").header("Host", t.host())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"newPassword\":\"NuevaClave456\"}")).hasStatus(204);
        assertThat(login("NuevaClave456")).isEqualTo(200);
        assertThat(login(t.adminPassword())).isEqualTo(401);
        // un solo uso
        assertThat(mvc.post().uri("/api/auth/password-reset/confirm").header("Host", t.host())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"newPassword\":\"OtraClave789\"}")).hasStatus(401);
    }

    @Test
    void unknownEmailIsSilently202WithoutMail() {
        assertThat(requestReset("nadie@" + t.slug() + ".test")).isEqualTo(202);
        assertThat(mails.sent()).isEmpty();
    }

    @Test
    void changePasswordRequiresCurrentPasswordAndPolicy() throws Exception {
        String access = accessToken(t.adminPassword());
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"mal\",\"newPassword\":\"NuevaClave456\"}")).hasStatus(401);
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"%s\",\"newPassword\":\"corta\"}".formatted(t.adminPassword()))).hasStatus(422);
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"%s\",\"newPassword\":\"NuevaClave456\"}".formatted(t.adminPassword()))).hasStatus(204);
        assertThat(login("NuevaClave456")).isEqualTo(200);
    }

    @Test
    void garbageTokenIs401() {
        assertThat(confirm("no-existe", "NuevaClave456")).isEqualTo(401);
    }

    @Test
    void weakPasswordOnConfirmIs422AndTokenStaysUsable() {
        assertThat(requestReset(t.adminEmail())).isEqualTo(202);
        String token = lastTokenFromMail();
        assertThat(confirm(token, "corta")).isEqualTo(422);
        assertThat(confirm(token, "NuevaClave456")).isEqualTo(204);
        assertThat(login("NuevaClave456")).isEqualTo(200);
    }

    @Test
    void mailFailureStillReturns202() {
        mails.failing(true);
        assertThat(requestReset(t.adminEmail())).isEqualTo(202);
        assertThat(mails.sent()).isEmpty();
    }

    @Test
    void expiredTokenIs401() {
        assertThat(requestReset(t.adminEmail())).isEqualTo(202);
        String token = lastTokenFromMail();
        int updated = TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> em.createNativeQuery(
                "update password_reset_token set expires_at = ?1 where user_id = ?2")
                .setParameter(1, Instant.now().minusSeconds(60)).setParameter(2, t.adminUserId()).executeUpdate()));
        assertThat(updated).isEqualTo(1);
        assertThat(confirm(token, "NuevaClave456")).isEqualTo(401);
        assertThat(login(t.adminPassword())).isEqualTo(200);
    }

    @Test
    void newRequestInvalidatesEarlierOutstandingTokens() {
        assertThat(requestReset(t.adminEmail())).isEqualTo(202);
        String first = lastTokenFromMail();
        assertThat(requestReset(t.adminEmail())).isEqualTo(202);
        String second = lastTokenFromMail();
        assertThat(second).isNotEqualTo(first);
        assertThat(confirm(first, "NuevaClave456")).isEqualTo(401);
        assertThat(confirm(second, "NuevaClave456")).isEqualTo(204);
    }

    @Test
    void concurrentConfirmWithSameTokenYieldsExactlyOneSuccess() throws Exception {
        assertThat(requestReset(t.adminEmail())).isEqualTo(202);
        String token = lastTokenFromMail();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (String pwd : List.of("ClaveUno12345", "ClaveDos12345")) {
            futures.add(pool.submit(() -> { start.await(); return confirm(token, pwd); }));
        }
        start.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : futures) statuses.add(f.get());
        pool.shutdown();
        assertThat(statuses).containsExactlyInAnyOrder(204, 401);
    }

    @Test
    void confirmRevokesExistingSessionsAndClearsLockout() throws Exception {
        String refresh = refreshTokenOf(t.adminPassword());
        for (int i = 0; i < 5; i++) assertThat(login("incorrecta")).isEqualTo(401);
        assertThat(login(t.adminPassword())).isEqualTo(423);
        assertThat(requestReset(t.adminEmail())).isEqualTo(202);
        assertThat(confirm(lastTokenFromMail(), "NuevaClave456")).isEqualTo(204);
        assertThat(refresh(refresh)).isEqualTo(401);
        assertThat(login("NuevaClave456")).isEqualTo(200);
    }

    @Test
    void changePasswordRevokesExistingRefreshTokens() throws Exception {
        String refresh = refreshTokenOf(t.adminPassword());
        String access = accessToken(t.adminPassword());
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"%s\",\"newPassword\":\"NuevaClave456\"}".formatted(t.adminPassword()))).hasStatus(204);
        assertThat(refresh(refresh)).isEqualTo(401);
    }

    private int platformLogin(String password) {
        return mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"%s\"}".formatted(password)).exchange()
                .getResponse().getStatus();
    }

    private int platformChange(String token, String current, String next) {
        return mvc.post().uri("/api/auth/password/change").header("Host", "aulasvirtuales.cloud")
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"%s\",\"newPassword\":\"%s\"}".formatted(current, next)).exchange()
                .getResponse().getStatus();
    }

    @Test
    void platformAdminCanChangePassword() throws Exception {
        String root = "RootPassw0rd!";
        String body = mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"%s\"}".formatted(root)).exchange()
                .getResponse().getContentAsString();
        String token = JsonPath.read(body, "$.accessToken");
        try {
            assertThat(platformChange(token, "incorrecta123", "NuevaClave456")).isEqualTo(401);
            assertThat(platformChange(token, root, "corta")).isEqualTo(422);
            assertThat(platformChange(token, root, "NuevaClave456")).isEqualTo(204);
            assertThat(platformLogin(root)).isEqualTo(401);
            assertThat(platformLogin("NuevaClave456")).isEqualTo(200);
        } finally {
            // el admin raíz es compartido por toda la suite: restaurar la contraseña original
            platformChange(token, "NuevaClave456", root);
        }
        assertThat(platformLogin(root)).isEqualTo(200);
    }

    private String adminToken() throws Exception { return accessToken(t.adminPassword()); }

    private int createUser(String username, String locale, Boolean sendWelcome) throws Exception {
        String extra = sendWelcome == null ? "" : ",\"sendWelcome\":" + sendWelcome;
        return mvc.post().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + adminToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"email\":\"%s@%s.test\",\"displayName\":\"Ana\",\"password\":\"ClaveTemporal123\",\"locale\":\"%s\"%s}"
                        .formatted(username, username, t.slug(), locale, extra)).exchange().getResponse().getStatus();
    }

    private int loginAs(String login, String password) {
        return mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange().getResponse().getStatus();
    }

    /** Ciclo completo de una cuenta nueva: bienvenida en su idioma → crear contraseña con el enlace → entrar → aviso de cambio. */
    @Test
    void createdUserGetsAWelcomeLinkToChooseThePasswordAndThenAChangeNotice() throws Exception {
        assertThat(createUser("ana", "en", null)).isEqualTo(201);

        assertThat(mails.sent()).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo("ana@" + t.slug() + ".test");
            assertThat(m.subject()).startsWith("Welcome to");
            assertThat(m.body()).contains("Username: ana").contains("valid for 7 days").contains("https://" + t.host())
                    .doesNotContain("ClaveTemporal123");
        });
        String token = lastTokenFromMail();
        Instant expires = TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> (Instant) em.createNativeQuery(
                "select expires_at from password_reset_token where used_at is null order by created_at desc limit 1").getSingleResult()));
        assertThat(expires).isAfter(Instant.now().plus(java.time.Duration.ofDays(6)));

        assertThat(confirm(token, "MiClavePropia789")).isEqualTo(204);
        assertThat(loginAs("ana", "MiClavePropia789")).isEqualTo(200);
        assertThat(loginAs("ana", "ClaveTemporal123")).isEqualTo(401);
        assertThat(mails.sent()).hasSize(2);
        assertThat(mails.sent().get(1).subject()).startsWith("Your password at");
        assertThat(mails.sent().get(1).body()).contains("https://" + t.host() + "/forgot-password").doesNotContain("token=");
    }

    @Test
    void theAdminCanSkipTheWelcomeMail() throws Exception {
        assertThat(createUser("luis", "es", false)).isEqualTo(201);
        assertThat(mails.sent()).isEmpty();
        assertThat(loginAs("luis", "ClaveTemporal123")).isEqualTo(200);
    }

    @Test
    void aWelcomeMailFailureDoesNotUndoTheAccount() throws Exception {
        String admin = adminToken();
        mails.failing(true);
        assertThat(mvc.post().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"eva\",\"email\":\"eva@%s.test\",\"displayName\":\"Eva\",\"password\":\"ClaveTemporal123\"}".formatted(t.slug()))
                .exchange().getResponse().getStatus()).isEqualTo(201);
        mails.failing(false);
        assertThat(loginAs("eva", "ClaveTemporal123")).isEqualTo(200);
    }

    @Test
    void changingThePasswordFromTheProfileSendsANotice() throws Exception {
        String access = adminToken();
        mails.clear();
        assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"%s\",\"newPassword\":\"OtraClave2024x\"}".formatted(t.adminPassword()))).hasStatus(204);
        assertThat(mails.sent()).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo(t.adminEmail());
            assertThat(m.subject()).contains("contraseña");
        });
    }

    // ---- el hash de la contraseña (Argon2, caro a propósito) se calcula sin transacción abierta: no retiene una conexión del pool

    @Test
    void confirmingAResetHashesTheNewPasswordWithNoConnectionHeld() {
        assertThat(requestReset(t.adminEmail())).isEqualTo(202);
        String token = lastTokenFromMail();
        try (HashProbe probe = HashProbe.install(context)) {
            assertThat(confirm(token, "NuevaClave456")).isEqualTo(204);
            assertThat(probe.withConnection()).containsExactly(false);
        }
        assertThat(login("NuevaClave456")).isEqualTo(200);
    }

    /** Un enlace inventado o ya usado se rechaza antes de calcular nada: el formulario es público y cada cálculo cuesta 16 MiB. */
    @Test
    void aTokenThatIsNotUsableCostsNoHash() {
        assertThat(requestReset(t.adminEmail())).isEqualTo(202);
        String token = lastTokenFromMail();
        assertThat(confirm(token, "NuevaClave456")).isEqualTo(204);
        try (HashProbe probe = HashProbe.install(context)) {
            assertThat(confirm("no-existe", "OtraClave789")).isEqualTo(401);
            assertThat(confirm(token, "OtraClave789")).isEqualTo(401);
            assertThat(probe.withConnection()).isEmpty();
        }
        assertThat(login("NuevaClave456")).isEqualTo(200);
    }

    @Test
    void changingThePasswordFromTheProfileHashesWithNoConnectionHeld() throws Exception {
        String access = accessToken(t.adminPassword());
        try (HashProbe probe = HashProbe.install(context)) {
            assertThat(mvc.post().uri("/api/auth/password/change").header("Host", t.host()).header("Authorization", "Bearer " + access)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"currentPassword\":\"%s\",\"newPassword\":\"NuevaClave456\"}".formatted(t.adminPassword()))).hasStatus(204);
            assertThat(probe.withConnection()).containsExactly(false, false);   // comprobar la actual y calcular la nueva
        }
        assertThat(login("NuevaClave456")).isEqualTo(200);
    }
}
