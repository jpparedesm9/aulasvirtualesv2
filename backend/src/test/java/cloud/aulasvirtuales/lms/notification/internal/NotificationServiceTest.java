package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.TestNotificationTypes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Tope de correos en 2 para toda la clase: los demás casos usan como mucho dos destinatarios con correo. */
@TestPropertySource(properties = "app.notifications.max-email-per-publish=2")
class NotificationServiceTest extends AbstractIntegrationTest {

    private static final String ALL = TestNotificationTypes.ALL;
    private static final String BELL = TestNotificationTypes.BELL;
    private static final String MUST = TestNotificationTypes.MUST;

    @Autowired Notifications notifications;
    @Autowired TestFixtures fixtures;
    @Autowired MockMvcTester mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txm;
    @Autowired UserAccounts accounts;
    @Autowired RecordingEmailSender mail;
    @MockitoSpyBean PreferenceStore prefs;

    private final Logger logger = (Logger) LoggerFactory.getLogger(NotificationService.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    TestFixtures.ProvisionedTenant t;
    UUID tenant;
    UUID actor;
    UUID ana;
    UUID beto;
    UUID carla;
    UUID dani;
    UUID eva;
    UUID course;

    @BeforeEach
    void seed() {
        t = fixtures.provision("nsv");
        tenant = t.tenantId();
        actor = t.adminUserId();
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        ana = UUID.fromString(api.createUser(admin, "ana"));
        beto = UUID.fromString(api.createUser(admin, "beto"));
        carla = UUID.fromString(api.createUser(admin, "carla"));
        dani = UUID.fromString(api.createUser(admin, "dani"));
        eva = UUID.fromString(api.createUser(admin, "eva"));
        course = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"S1\",\"fullName\":\"Curso S\"}"), "$.id"));
        mail.clear();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logs);
        mail.clear();
    }

    <T> T inTenant(Supplier<T> action) { return TenantContext.runAs(tenant, action); }

    void inTenant(Runnable action) { TenantContext.runAs(tenant, action); }

    void publish(String type, Collection<UUID> recipients) { publish(type, recipients, null, List.of(), null); }

    void publish(String type, Collection<UUID> recipients, UUID courseId, List<String> params, String link) {
        inTenant(() -> notifications.publish(new NotificationRequest(type, recipients, actor, courseId, params, link)));
    }

    int rows(UUID user) { return count("SELECT count(*) FROM notification WHERE user_id = ?", user); }

    int emailRequested(UUID user) { return count("SELECT count(*) FROM notification WHERE user_id = ? AND email_requested_at IS NOT NULL", user); }

    /** SQL directo con la RLS aplicada (el rol de la app no ve filas sin app.tenant_id). */
    int count(String sql, Object arg) {
        return inTenant(() -> new TransactionTemplate(txm).execute(s -> jdbc.queryForObject(sql, Integer.class, arg)));
    }

    String emailOf(UUID user) { return inTenant(() -> accounts.findById(user).orElseThrow().email()); }

    List<String> recipientsOfSentMail() { return mail.sent().stream().map(EmailMessage::to).toList(); }

    @Test
    void aTypeWithoutTheOptInNeverReachesASuspendedAccount() {
        inTenant(() -> accounts.update(dani, null, null, null, UserAccount.UserStatusView.SUSPENDED, null));

        publish(MUST, List.of(ana, dani));

        assertThat(rows(ana)).isEqualTo(1);
        assertThat(rows(dani)).isZero();
        assertThat(recipientsOfSentMail()).containsExactly(emailOf(ana));
    }

    @Test
    void aTypeThatOptsInReachesSuspendedAccountsButNeverPendingOnes() {
        inTenant(() -> accounts.update(dani, null, null, null, UserAccount.UserStatusView.SUSPENDED, null));
        UUID pending = inTenant(() -> accounts.createPending(new NewUser("pendiente1", "pendiente1@x.test", "Pendiente", "ClaveSocio123", "es")).id());

        publish(TestNotificationTypes.SUSPENDED_TOO, List.of(ana, dani, pending));

        assertThat(rows(ana)).isEqualTo(1);
        assertThat(rows(dani)).isEqualTo(1);
        assertThat(rows(pending)).isZero();
        assertThat(recipientsOfSentMail()).containsExactlyInAnyOrder(emailOf(ana), emailOf(dani));
    }

    @Test
    void oneRowPerValidRecipientWithoutActorDuplicatesInactiveOrNulls() {
        inTenant(() -> accounts.update(dani, null, null, null, UserAccount.UserStatusView.SUSPENDED, null));

        publish(BELL, Arrays.asList(ana, ana, actor, null, dani, beto));
        assertThat(rows(ana)).isEqualTo(1);
        assertThat(rows(beto)).isEqualTo(1);
        assertThat(rows(actor)).isZero();
        assertThat(rows(dani)).isZero();

        publish(BELL, Set.of(ana, beto));
        assertThat(rows(ana)).isEqualTo(2);
        assertThat(rows(beto)).isEqualTo(2);
    }

    @Test
    void rowsAndEmailFollowTheCallersTransaction() {
        TransactionTemplate tx = new TransactionTemplate(txm);
        inTenant(() -> tx.executeWithoutResult(status -> {
            notifications.publish(new NotificationRequest(ALL, List.of(ana), actor, null, List.of(), null));
            status.setRollbackOnly();
        }));
        assertThat(rows(ana)).isZero();
        assertThat(mail.sent()).isEmpty();

        inTenant(() -> tx.executeWithoutResult(status -> {
            notifications.publish(new NotificationRequest(ALL, List.of(ana), actor, null, List.of(), null));
            assertThat(mail.sent()).as("el correo sale tras el commit, no antes").isEmpty();
        }));
        assertThat(rows(ana)).isEqualTo(1);
        assertThat(recipientsOfSentMail()).containsExactly(emailOf(ana));
    }

    @Test
    void allModeRequestsAndSendsOneEmail() {
        publish(ALL, List.of(ana));
        assertThat(rows(ana)).isEqualTo(1);
        assertThat(emailRequested(ana)).isEqualTo(1);
        assertThat(recipientsOfSentMail()).containsExactly(emailOf(ana));
    }

    @Test
    void emailIsInTheRecipientsLanguageWithAnAbsoluteLink() {
        inTenant(() -> accounts.update(beto, null, "en", null, null, null));

        publish("system.test", List.of(ana, beto), null, List.of("Persona"), "/cursos/abc");

        EmailMessage toAna = mail.sent().stream().filter(m -> m.to().equals(emailOf(ana))).findFirst().orElseThrow();
        EmailMessage toBeto = mail.sent().stream().filter(m -> m.to().equals(emailOf(beto))).findFirst().orElseThrow();
        assertThat(toAna.subject()).isEqualTo("Aviso de prueba");
        assertThat(toAna.body()).startsWith("Hola Persona").contains("https://" + t.host() + "/cursos/abc");
        assertThat(toBeto.subject()).isEqualTo("Test notification");
        assertThat(toBeto.body()).startsWith("Hello Persona").contains("https://" + t.host() + "/cursos/abc");
    }

    @Test
    void inAppModeCreatesARowWithoutEmail() {
        publish(BELL, List.of(ana));
        assertThat(rows(ana)).isEqualTo(1);
        assertThat(emailRequested(ana)).isZero();
        assertThat(mail.sent()).isEmpty();
    }

    @Test
    void typePreferenceNoneCreatesNoRow() {
        inTenant(() -> prefs.setType(ana, ALL, NotificationMode.NONE));
        publish(ALL, List.of(ana, beto));
        assertThat(rows(ana)).isZero();
        assertThat(rows(beto)).isEqualTo(1);
        assertThat(recipientsOfSentMail()).containsExactly(emailOf(beto));
    }

    @Test
    void coursePreferenceNoneBeatsTypePreferenceAll() {
        inTenant(() -> {
            prefs.setType(ana, ALL, NotificationMode.ALL);
            prefs.setCourse(ana, course, NotificationMode.NONE);
        });
        publish(ALL, List.of(ana), course, List.of(), null);
        assertThat(rows(ana)).isZero();
        assertThat(mail.sent()).isEmpty();
    }

    @Test
    void mandatoryTypeIgnoresPreferences() {
        inTenant(() -> {
            prefs.setType(ana, MUST, NotificationMode.NONE);
            prefs.setCourse(ana, course, NotificationMode.NONE);
        });
        publish(MUST, List.of(ana), course, List.of(), null);
        assertThat(rows(ana)).isEqualTo(1);
        assertThat(emailRequested(ana)).isEqualTo(1);
        assertThat(recipientsOfSentMail()).containsExactly(emailOf(ana));
    }

    @Test
    void emailCapKeepsTheFirstRecipientsInTheOrderReceivedAndWarns() {
        publish(ALL, List.of(eva, dani, carla, beto, ana));

        for (UUID user : List.of(eva, dani, carla, beto, ana)) assertThat(rows(user)).isEqualTo(1);
        assertThat(emailRequested(eva)).isEqualTo(1);
        assertThat(emailRequested(dani)).isEqualTo(1);
        assertThat(emailRequested(carla) + emailRequested(beto) + emailRequested(ana)).isZero();
        assertThat(recipientsOfSentMail()).containsExactly(emailOf(eva), emailOf(dani));
        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).contains(ALL).contains("5").contains("2");
        });
    }

    @Test
    void emailFailureKeepsTheRowsAndLogsWithoutAddressOrParams() {
        mail.failing(true);

        assertThatCode(() -> publish(ALL, List.of(ana, beto), null, List.of("dato-secreto"), "/x")).doesNotThrowAnyException();

        assertThat(rows(ana)).isEqualTo(1);
        assertThat(rows(beto)).isEqualTo(1);
        List<ILoggingEvent> failures = logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
        assertThat(failures).hasSize(2);
        assertThat(failures).anySatisfy(e -> assertThat(e.getFormattedMessage()).contains(ana.toString()));
        assertThat(failures).anySatisfy(e -> assertThat(e.getFormattedMessage()).contains(beto.toString()));
        assertThat(failures).allSatisfy(e -> assertThat(e.getFormattedMessage())
                .contains(ALL).contains("IllegalStateException")
                .doesNotContain("@").doesNotContain("dato-secreto").doesNotContain("mail down"));
    }

    @Test
    void aBulkMailTheLaneDoesNotAdmitKeepsTheRowsAndIsOnlyLogged() {
        mail.rejectingBulk(true);   // carril de avisos lleno: el correo del aviso se pierde, como hasta ahora, solo con un aviso en el log

        assertThatCode(() -> publish(ALL, List.of(ana, beto), null, List.of("dato-secreto"), "/x")).doesNotThrowAnyException();

        assertThat(rows(ana)).isEqualTo(1);
        assertThat(rows(beto)).isEqualTo(1);
        assertThat(mail.sent()).isEmpty();
        List<ILoggingEvent> failures = logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
        assertThat(failures).hasSize(2).allSatisfy(e -> assertThat(e.getFormattedMessage())
                .contains(ALL).contains("MailRejectedException").doesNotContain("@").doesNotContain("dato-secreto"));
    }

    @Test
    void invalidRequestsThrowIllegalArgument() {
        assertThatThrownBy(() -> publish("test.unknown", List.of(ana))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> publish(ALL, List.of(ana), null, List.of(), "https://evil.test")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> publish(ALL, List.of(ana), null, List.of("1", "2", "3", "4", "5", "6"), null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(rows(ana)).isZero();
    }

    @Test
    void emptyRecipientsDoNothing() {
        publish(ALL, List.of());
        publish(ALL, List.of(actor));
        assertThat(rows(actor)).isZero();
        assertThat(mail.sent()).isEmpty();
        verify(prefs, never()).find(any(), any(), any());
    }

    @Test
    void resolvesModesForFiftyRecipientsWithOnePreferenceQuery() {
        List<UUID> many = new ArrayList<>();
        inTenant(() -> {
            for (int i = 0; i < 50; i++) {
                many.add(accounts.create(new NewUser("member" + i, "m" + i + "@" + t.slug() + ".test", "M " + i, "ClaveUser123", "es")).id());
            }
        });

        publish(BELL, many, course, List.of(), null);

        verify(prefs, times(1)).find(any(), any(), any());
        assertThat(count("SELECT count(*) FROM notification WHERE type = ?", BELL)).isEqualTo(50);
    }
}
