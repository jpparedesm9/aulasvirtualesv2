package cloud.aulasvirtuales.lms.assignment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.assignment.internal.AssignmentStore.Config;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** SQL del almacén de tareas: alta, lectura con curso, edición, máxima calificación y reclamo único del recordatorio. */
class AssignmentStoreTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Materials materials;
    @Autowired AssignmentStore store;
    @Autowired javax.sql.DataSource dataSource;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID courseId;
    UUID sectionId;
    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    @BeforeEach
    void seed() {
        t = fixtures.provision("asg");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"T1\",\"fullName\":\"Tareas\"}"), "$.id"));
        sectionId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"S\"}"), "$.id"));
    }

    UUID newItem() {
        var principal = new AuthenticatedPrincipal(t.adminUserId(), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return TenantContext.runAs(t.tenantId(), () -> materials.createActivityItem(courseId, sectionId, "Tarea", ItemKind.ASSIGNMENT));
    }

    Config config(UUID item, Instant due) {
        return new Config(item, courseId, "Consigna", true, true, false, 3, 1024L, 200, now.minusSeconds(3600), due,
                due == null ? null : due.plusSeconds(3600), new BigDecimal("10.00"));
    }

    @Test
    void insertFindUpdateAndMaxGrade() {
        UUID item = newItem();
        TenantContext.runAs(t.tenantId(), () -> {
            assertThat(store.findByItem(item)).isEmpty();
            store.insert(config(item, now.plusSeconds(600)));
            Config found = store.findByItem(item).orElseThrow();
            assertThat(found).isEqualTo(config(item, now.plusSeconds(600)));   // incluye courseId del ítem
            assertThat(store.findByItemForUpdate(item)).isPresent();
            assertThat(store.findByItemForShare(item)).isPresent();
            assertThat(store.maxGrade(item)).isNull();

            Config edited = new Config(item, courseId, "Nueva", false, true, true, 5, 2048L, null, null, null, null, new BigDecimal("20"));
            store.update(edited);
            assertThat(store.findByItem(item).orElseThrow()).usingRecursiveComparison().ignoringFields("maxPoints").isEqualTo(edited);
            assertThat(store.findByItem(item).orElseThrow().maxPoints()).isEqualByComparingTo("20");
        });
    }

    @Test
    void maxGradeIsHighestSavedPoints() {
        UUID item = newItem();
        TenantContext.runAs(t.tenantId(), () -> store.insert(config(item, null)));
        UUID u1 = user("ana"), u2 = user("beto");
        sql(u1, item, "7.5");
        sql(u2, item, "9");
        TenantContext.runAs(t.tenantId(), () -> assertThat(store.maxGrade(item)).isEqualByComparingTo("9"));
    }

    @Test
    void reminderIsClaimedOnceWithinLead() {
        UUID soon = newItem(), far = newItem(), none = newItem();
        Duration lead = Duration.ofHours(24);
        TenantContext.runAs(t.tenantId(), () -> {
            store.insert(config(soon, now.plus(Duration.ofHours(5))));
            store.insert(config(far, now.plus(Duration.ofHours(48))));
            store.insert(config(none, null));
            assertThat(store.reminderCandidates(now, lead)).extracting(Config::itemId).containsExactly(soon);
            assertThat(store.claimReminder(far, now, lead)).isFalse();
            assertThat(store.claimReminder(none, now, lead)).isFalse();
            assertThat(store.claimReminder(soon, now, lead)).isTrue();
            assertThat(store.claimReminder(soon, now, lead)).isFalse();
            assertThat(store.reminderCandidates(now, lead)).isEmpty();
        });
    }

    @Test
    void changingDueAtReArmsTheReminderButSameDueKeepsIt() {
        UUID item = newItem();
        Duration lead = Duration.ofHours(24);
        Instant due = now.plus(Duration.ofHours(5));
        TenantContext.runAs(t.tenantId(), () -> {
            store.insert(config(item, due));
            assertThat(store.claimReminder(item, now, lead)).isTrue();
            // mismo plazo (aunque llegue con nanosegundos de más: Postgres guarda microsegundos): la marca se conserva
            store.update(new Config(item, courseId, "Otra", true, true, false, 3, 1024L, 200, null, due.plusNanos(100), null, new BigDecimal("10")));
            assertThat(store.reminderCandidates(now, lead)).isEmpty();
            // plazo distinto: la marca vuelve a NULL y el recordatorio se puede reclamar otra vez
            store.update(new Config(item, courseId, "Otra", true, true, false, 3, 1024L, 200, null, now.plus(Duration.ofHours(6)), null,
                    new BigDecimal("10")));
            assertThat(store.reminderCandidates(now, lead)).extracting(Config::itemId).containsExactly(item);
            assertThat(store.claimReminder(item, now, lead)).isTrue();
        });
    }

    private UUID user(String name) {
        return UUID.fromString(api.createUser(admin, name));
    }

    private void sql(UUID user, UUID item, String points) {
        new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.support.JdbcTransactionManager(dataSource))
                .executeWithoutResult(st -> {
                    var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
                    jdbc.execute("SELECT set_config('app.tenant_id', '" + t.tenantId() + "', true)");
                    jdbc.update("INSERT INTO assignment_submission(id, tenant_id, item_id, user_id, submitted_at, updated_at, points, graded_at) "
                            + "VALUES (?, ?, ?, ?, now(), now(), ?::numeric, now())", UUID.randomUUID(), t.tenantId(), item, user, points);
                });
    }
}
