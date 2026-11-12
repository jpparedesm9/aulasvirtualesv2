package cloud.aulasvirtuales.lms.userimport.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.NewUserWithoutPassword;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.userimport.internal.domain.WelcomeQueueEntry;
import cloud.aulasvirtuales.lms.userimport.internal.domain.WelcomeQueueEntry.Status;
import cloud.aulasvirtuales.lms.userimport.internal.repo.WelcomeQueueRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** Cola persistida de bienvenidas: ritmo por institución, saltos, reintentos, unicidad, «Enviar bienvenida» y limpieza. */
class WelcomeQueueTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired UserAccounts accounts;
    @Autowired WelcomeQueue queue;
    @Autowired WelcomeJobs jobs;
    @Autowired WelcomeQueueRepository entries;
    @Autowired RecordingEmailSender mails;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void seed() {
        t = fixtures.provision("cola");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        mails.clear();
    }

    private UUID passwordless(TestFixtures.ProvisionedTenant in, String username) {
        return TenantContext.runAs(in.tenantId(), () -> accounts.createWithoutPassword(
                new NewUserWithoutPassword(username, username + "@" + in.slug() + ".test", "Persona " + username, "es")).id());
    }

    private int enqueue(TestFixtures.ProvisionedTenant in, List<UUID> ids) {
        return TenantContext.runAs(in.tenantId(), () -> queue.enqueue(ids, null));
    }

    private int deliver(TestFixtures.ProvisionedTenant in) {
        return TenantContext.runAs(in.tenantId(), () -> jobs.deliver());
    }

    private List<WelcomeQueueEntry> all(TestFixtures.ProvisionedTenant in) {
        return TenantContext.runAs(in.tenantId(), () -> entries.findAll());
    }

    private WelcomeQueueEntry entryOf(UUID userId) {
        return all(t).stream().filter(e -> e.getUserId().equals(userId)).reduce((a, b) -> b.getCreatedAt().isAfter(a.getCreatedAt()) ? b : a).orElseThrow();
    }

    private long count(TestFixtures.ProvisionedTenant in, Status status) {
        return all(in).stream().filter(e -> e.getStatus() == status).count();
    }

    @Test
    void deliveringTakesAtMostFiftyPerTickAndTenant() {
        List<UUID> ids = IntStream.range(0, 120).mapToObj(i -> passwordless(t, "persona" + i)).toList();
        assertThat(enqueue(t, ids)).isEqualTo(120);
        TestFixtures.ProvisionedTenant other = fixtures.provision("cola-otra");
        List<UUID> otherIds = IntStream.range(0, 3).mapToObj(i -> passwordless(other, "otra" + i)).toList();
        assertThat(enqueue(other, otherIds)).isEqualTo(3);
        mails.clear();

        assertThat(deliver(t)).isEqualTo(50);
        assertThat(mails.bulk()).hasSize(50).allSatisfy(b -> assertThat(b.tenantId()).isEqualTo(t.tenantId()));
        assertThat(count(t, Status.DELIVERED)).isEqualTo(50);
        // la pasada de una institución no toca la cola de otra
        assertThat(count(other, Status.PENDING)).isEqualTo(3);

        assertThat(deliver(t)).isEqualTo(50);
        assertThat(deliver(t)).isEqualTo(20);
        assertThat(deliver(t)).isZero();
        assertThat(mails.bulk()).hasSize(120);
        assertThat(count(t, Status.DELIVERED)).isEqualTo(120);
        // cada cuenta recibió exactamente una bienvenida, y las más antiguas salieron primero
        assertThat(mails.bulk().stream().map(b -> b.message().to()).collect(Collectors.toSet())).hasSize(120);
        assertThat(mails.bulk().get(0).message().to()).isEqualTo("persona0@" + t.slug() + ".test");
        assertThat(all(t)).allSatisfy(e -> assertThat(e.getDeliveredAt()).isNotNull());

        assertThat(deliver(other)).isEqualTo(3);
    }

    @Test
    void anAccountThatAlreadyLoggedInOrIsSuspendedIsSkipped() {
        UUID loggedIn = UUID.fromString(api.createUser(admin, "ya.entro"));
        api.login("ya.entro", "ClaveUser123");
        UUID suspended = passwordless(t, "suspendida");
        TenantContext.runAs(t.tenantId(), () -> accounts.update(suspended, null, null, null, UserAccount.UserStatusView.SUSPENDED, null));
        UUID fresh = passwordless(t, "nueva");
        assertThat(enqueue(t, List.of(loggedIn, suspended, fresh))).isEqualTo(3);
        mails.clear();

        assertThat(deliver(t)).isEqualTo(3);

        assertThat(entryOf(loggedIn).getStatus()).isEqualTo(Status.SKIPPED);
        assertThat(entryOf(suspended).getStatus()).isEqualTo(Status.SKIPPED);
        assertThat(entryOf(fresh).getStatus()).isEqualTo(Status.DELIVERED);
        assertThat(mails.bulk()).singleElement().satisfies(b -> assertThat(b.message().to()).isEqualTo("nueva@" + t.slug() + ".test"));
        assertThat(mails.sent()).hasSize(1);
    }

    @Test
    void aMailExceptionLeavesItPendingAndAfterFiveAttemptsFailed() {
        UUID u = passwordless(t, "sin.correo");
        UUID recovers = passwordless(t, "se.recupera");
        enqueue(t, List.of(u));
        mails.failingBulk(true);

        for (int attempt = 1; attempt <= 4; attempt++) {
            deliver(t);
            WelcomeQueueEntry e = entryOf(u);
            assertThat(e.getStatus()).isEqualTo(Status.PENDING);
            assertThat(e.getAttempts()).isEqualTo(attempt);
            assertThat(e.getLastError()).contains("Correo sin configurar");
            assertThat(e.getDeliveredAt()).isNull();
        }
        deliver(t);
        assertThat(entryOf(u).getStatus()).isEqualTo(Status.FAILED);
        assertThat(entryOf(u).getAttempts()).isEqualTo(5);
        assertThat(entryOf(u).getLastError()).contains("Correo sin configurar");
        assertThat(mails.sent()).isEmpty();

        // una entrega que ya falló del todo no se vuelve a intentar
        mails.failingBulk(false);
        assertThat(deliver(t)).isZero();
        assertThat(entryOf(u).getAttempts()).isEqualTo(5);
        assertThat(mails.sent()).isEmpty();

        // un fallo pasajero: la siguiente pasada la entrega
        enqueue(t, List.of(recovers));
        mails.failingBulk(true);
        deliver(t);
        mails.failingBulk(false);
        deliver(t);
        assertThat(entryOf(recovers).getStatus()).isEqualTo(Status.DELIVERED);
        assertThat(entryOf(recovers).getAttempts()).isEqualTo(1);
        assertThat(entryOf(recovers).getLastError()).isNull();
        assertThat(mails.bulk()).singleElement().satisfies(b -> assertThat(b.message().to()).isEqualTo("se.recupera@" + t.slug() + ".test"));
    }

    @Test
    void aWelcomeTheMailLaneDoesNotAdmitStaysPendingAndIsRetried() {
        UUID u = passwordless(t, "carril.lleno");
        enqueue(t, List.of(u));
        mails.rejectingBulk(true);   // carril de avisos lleno, cupo de la institución agotado o apagándose

        assertThat(deliver(t)).isEqualTo(1);
        WelcomeQueueEntry e = entryOf(u);
        assertThat(e.getStatus()).isEqualTo(Status.PENDING);
        assertThat(e.getAttempts()).isEqualTo(1);
        assertThat(e.getLastError()).contains("MailRejectedException");
        assertThat(mails.bulk()).isEmpty();

        mails.rejectingBulk(false);
        deliver(t);
        assertThat(entryOf(u).getStatus()).isEqualTo(Status.DELIVERED);
        assertThat(mails.bulk()).singleElement().satisfies(b -> assertThat(b.message().to()).isEqualTo("carril.lleno@" + t.slug() + ".test"));
    }

    @Test
    void aRejectionFromTheMailLaneStopsTheTenantsPass() {
        List<UUID> ids = IntStream.range(0, 3).mapToObj(i -> passwordless(t, "rechazo" + i)).toList();
        enqueue(t, ids);
        mails.rejectingBulk(true);   // el carril no cambia dentro de la misma pasada: intentar las demás solo les gastaría un intento

        assertThat(deliver(t)).isEqualTo(1);

        assertThat(ids.stream().map(this::entryOf)).allSatisfy(e -> assertThat(e.getStatus()).isEqualTo(Status.PENDING));
        assertThat(ids.stream().map(id -> entryOf(id).getAttempts())).containsExactlyInAnyOrder(1, 0, 0);
        assertThat(mails.bulk()).isEmpty();

        // la pasada siguiente, con el carril libre, las entrega todas
        mails.rejectingBulk(false);
        assertThat(deliver(t)).isEqualTo(3);
        assertThat(ids.stream().map(this::entryOf)).allSatisfy(e -> assertThat(e.getStatus()).isEqualTo(Status.DELIVERED));

        // otro fallo (correo sin configurar) no detiene la pasada: cada entrada anota su intento, como antes
        List<UUID> more = IntStream.range(0, 2).mapToObj(i -> passwordless(t, "fallo" + i)).toList();
        enqueue(t, more);
        mails.failingBulk(true);
        assertThat(deliver(t)).isEqualTo(2);
        assertThat(more.stream().map(id -> entryOf(id).getAttempts())).containsExactly(1, 1);
        mails.failingBulk(false);
    }

    @Test
    void anAccountHasAtMostOnePendingWelcome() {
        UUID u = passwordless(t, "unica");
        UUID other = passwordless(t, "otra");

        assertThat(enqueue(t, List.of(u, u))).isEqualTo(1);
        assertThat(enqueue(t, List.of(u, other))).isEqualTo(1);
        assertThat(count(t, Status.PENDING)).isEqualTo(2);

        deliver(t);
        assertThat(mails.bulk()).hasSize(2);
        // entregada la anterior, puede volver a ponerse en cola (p. ej. «Enviar bienvenida»)
        assertThat(enqueue(t, List.of(u))).isEqualTo(1);
        assertThat(count(t, Status.PENDING)).isEqualTo(1);
    }

    @Test
    void sendWelcomeQueuesOnlyActiveAccountsThatNeverLoggedIn() {
        UUID a = passwordless(t, "nunca.a");
        UUID b = passwordless(t, "nunca.b");
        UUID suspended = passwordless(t, "suspendida");
        TenantContext.runAs(t.tenantId(), () -> accounts.update(suspended, null, null, null, UserAccount.UserStatusView.SUSPENDED, null));
        UUID foreign = passwordless(fixtures.provision("cola-ajena"), "ajena");
        // el administrador ya entró; una cuenta inexistente y la de otra institución no cuentan
        String body = "{\"userIds\":[\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\"]}"
                .formatted(a, b, suspended, t.adminUserId(), UUID.randomUUID(), foreign);
        mails.clear();   // el alta de la otra institución manda su propio correo

        var r = api.post(admin, "/api/tenant/users/welcome", body);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Integer>json(r, "$.queued")).isEqualTo(2);
        assertThat(TenantApi.<Integer>json(r, "$.skipped")).isEqualTo(4);
        assertThat(all(t)).extracting(WelcomeQueueEntry::getUserId).containsExactlyInAnyOrder(a, b);
        assertThat(all(t)).allSatisfy(e -> assertThat(e.getStatus()).isEqualTo(Status.PENDING));
        // nada sale en el acto: lo entrega el planificador
        assertThat(mails.sent()).isEmpty();

        // repetir no duplica: siguen en cola una vez cada una
        var again = api.post(admin, "/api/tenant/users/welcome", "{\"userIds\":[\"%s\",\"%s\"]}".formatted(a, b));
        assertThat(TenantApi.<Integer>json(again, "$.queued")).isEqualTo(2);
        assertThat(all(t)).hasSize(2);

        // sin users:manage → 403
        api.createUser(admin, "alumno");
        String student = api.login("alumno", "ClaveUser123");
        assertThat(api.post(student, "/api/tenant/users/welcome", "{\"userIds\":[\"%s\"]}".formatted(a))).hasStatus(403);

        // como mucho 500 por petición, y al menos una (validación: 422, como el resto de la API)
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 501; i++) many.add("\"" + UUID.randomUUID() + "\"");
        assertThat(api.post(admin, "/api/tenant/users/welcome", "{\"userIds\":[" + String.join(",", many) + "]}")).hasStatus(422);
        assertThat(api.post(admin, "/api/tenant/users/welcome", "{\"userIds\":[]}")).hasStatus(422);
        assertThat(all(t)).hasSize(2);
    }

    @Test
    void oldEntriesAreCleanedAfterThirtyDays() {
        UUID oldDelivered = passwordless(t, "vieja.entregada");
        UUID oldFailed = passwordless(t, "vieja.fallida");
        UUID oldPending = passwordless(t, "vieja.pendiente");
        UUID recent = passwordless(t, "reciente");
        enqueue(t, List.of(oldDelivered, oldFailed, recent));
        deliver(t);
        enqueue(t, List.of(oldPending));
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> {
            jdbc.update("update welcome_queue set created_at = now() - interval '31 days' where user_id in (?, ?, ?)", oldDelivered, oldFailed, oldPending);
            jdbc.update("update welcome_queue set status = 'FAILED', attempts = 5 where user_id = ?", oldFailed);
            // una de hace 29 días se queda
            jdbc.update("update welcome_queue set created_at = now() - interval '29 days' where user_id = ?", recent);
        }));

        assertThat(TenantContext.runAs(t.tenantId(), () -> jobs.cleanup())).isEqualTo(2);

        // las pendientes nunca se borran, por antiguas que sean
        assertThat(all(t)).extracting(WelcomeQueueEntry::getUserId).containsExactlyInAnyOrder(oldPending, recent);
    }
}
