package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.auth.WelcomeMail;
import cloud.aulasvirtuales.lms.identity.NewUserWithoutPassword;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.mail.internal.MailException;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** Bienvenida de la carga masiva: el correo de bienvenida de hoy, por el carril masivo y con un enlace nuevo de 7 días. */
class WelcomeMailTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired UserAccounts accounts;
    @Autowired WelcomeMail welcome;
    @Autowired RecordingEmailSender mails;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;

    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("bienv"); mails.clear(); }

    private UserAccount passwordless(String username, String locale) {
        return TenantContext.runAs(t.tenantId(), () -> accounts.createWithoutPassword(
                new NewUserWithoutPassword(username, username + "@" + t.slug() + ".test", "Persona " + username, locale)));
    }

    private boolean sendBulk(UUID userId) {
        return TenantContext.runAs(t.tenantId(), () -> welcome.sendBulk(userId));
    }

    private static String tokenOf(String body) {
        Matcher m = Pattern.compile("/reset-password\\?token=([A-Za-z0-9_-]+)").matcher(body);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private Map<String, Object> tokenRow(String raw) {
        return TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> jdbc.queryForMap(
                "select expires_at, used_at from password_reset_token where token_hash = ?", TokenService.hash(raw))));
    }

    private int confirm(String token, String newPassword) {
        return mvc.post().uri("/api/auth/password-reset/confirm").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, newPassword)).exchange().getResponse().getStatus();
    }

    @Test
    void theWelcomeGoesThroughTheBulkLaneWithAFreshSevenDayLink() {
        UserAccount u = passwordless("lucia", "en");
        assertThat(sendBulk(u.id())).isTrue();
        String first = tokenOf(mails.bulk().get(0).message().body());
        mails.clear();

        Instant before = Instant.now();
        assertThat(sendBulk(u.id())).isTrue();

        // por el carril masivo, con la institución, y nada más por el transaccional
        assertThat(mails.bulk()).singleElement().satisfies(b -> {
            assertThat(b.tenantId()).isEqualTo(t.tenantId());
            assertThat(b.message().to()).isEqualTo("lucia@" + t.slug() + ".test");
            // el correo de bienvenida de hoy, en el idioma de la cuenta
            assertThat(b.message().subject()).startsWith("Welcome to");
            assertThat(b.message().body()).contains("Username: lucia").contains("valid for 7 days")
                    .contains("https://" + t.host() + "/reset-password?token=");
        });
        assertThat(mails.sent()).hasSize(1);

        String second = tokenOf(mails.bulk().get(0).message().body());
        assertThat(second).isNotEqualTo(first);
        Instant expires = ((java.sql.Timestamp) tokenRow(second).get("expires_at")).toInstant();
        assertThat(expires).isBetween(before.plus(Duration.ofDays(7)).minusSeconds(5), Instant.now().plus(Duration.ofDays(7)).plusSeconds(5));
        // el enlace anterior queda invalidado: no sirve para crear la contraseña; el nuevo sí
        assertThat(tokenRow(first).get("used_at")).isNotNull();
        assertThat(confirm(first, "MiClavePropia789")).isEqualTo(401);
        assertThat(confirm(second, "MiClavePropia789")).isEqualTo(204);
    }

    @Test
    void aSuspendedAccountGetsNothingAndItsLinksStayAsTheyWere() {
        UserAccount u = passwordless("marta", "es");
        TenantContext.runAs(t.tenantId(), () -> accounts.update(u.id(), null, null, null, UserAccount.UserStatusView.SUSPENDED, null));

        assertThat(sendBulk(u.id())).isFalse();
        assertThat(sendBulk(UUID.randomUUID())).isFalse();

        assertThat(mails.sent()).isEmpty();
        Integer links = TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> jdbc.queryForObject(
                "select count(*) from password_reset_token where user_id = ?", Integer.class, u.id())));
        assertThat(links).isZero();
    }

    @Test
    void theMailedLinkSurvivesARollbackOfTheCallersTransaction() {
        UserAccount u = passwordless("rocio", "es");

        // la cola entrega dentro de la transacción de su entrada; si esa se deshace, el enlace que ya salió debe seguir valiendo
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> {
            assertThat(welcome.sendBulk(u.id())).isTrue();
            s.setRollbackOnly();
        }));

        String mailed = tokenOf(mails.bulk().get(0).message().body());
        assertThat(tokenRow(mailed).get("used_at")).isNull();
        assertThat(confirm(mailed, "MiClavePropia789")).isEqualTo(204);
    }

    @Test
    void whenTheMailServiceRefusesItTheMailExceptionReachesTheCaller() {
        UserAccount u = passwordless("pablo", "es");
        mails.failingBulk(true);

        assertThatThrownBy(() -> sendBulk(u.id())).isInstanceOf(MailException.class);
        assertThat(mails.sent()).isEmpty();
    }
}
