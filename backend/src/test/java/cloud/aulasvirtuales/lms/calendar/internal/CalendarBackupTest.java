package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Los eventos van en el respaldo de la institución y vuelven con su secuencia y su marca de recordatorio. */
@Import(CalendarBackupTest.MemoryStorage.class)
class CalendarBackupTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, courseId;

    @BeforeEach
    void seed() {
        t = fixtures.provision("calbak");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CB1\",\"fullName\":\"Respaldo 1\"}"), "$.id");
        // Como EventFlowTest: el administrador no es del curso; los eventos del curso los gestiona su profesor matriculado.
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(teacherId))).hasStatus(201);
        teacher = api.login("profe", "ClaveUser123");
    }

    /** Como CalendarQueryFlowTest: algunas pruebas de migración cuentan filas globales, así que no se dejan instituciones sueltas. */
    @AfterEach
    void cleanUp() {
        if (t == null) return; // el seed falló antes de crear la institución
        superuser(jdbc -> jdbc.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            work.accept(new JdbcTemplate(ds));
        } finally {
            ds.destroy();
        }
    }

    @Test
    void seriesThenOccurrencesThenAttendanceAreBackedUp() {
        assertThat(new CalendarBackupContributor().tables()).extracting(t -> t.name()).containsExactly("event_series", "event", "event_meeting_join", "event_attendance");
    }

    @Test
    void restoreBringsBackASeriesWithItsOccurrences() {
        UUID tenant = t.tenantId();
        Instant start = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        UUID seriesId = UUID.randomUUID();
        superuser(jdbc -> {
            jdbc.update("""
                    INSERT INTO event_series (id, tenant_id, freq, interval_n, occurrence_count, timezone, start_date, created_by)
                    VALUES (?, ?, 'DAILY', 1, 2, 'UTC', ?, ?)""", seriesId, tenant, java.sql.Date.valueOf(start.atZone(java.time.ZoneOffset.UTC).toLocalDate()), t.adminUserId());
            for (int d = 0; d < 2; d++) {
                Instant at = start.plus(d, ChronoUnit.DAYS);
                jdbc.update("""
                        INSERT INTO event (tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by,
                                           series_id, series_date, detached)
                        VALUES (?, 'Diaria', ?, 60, 'UTC', 'ONLINE', 'https://zoom.us/j/1', ?, ?, ?, ?)""",
                        tenant, Timestamp.from(at), t.adminUserId(), seriesId, java.sql.Date.valueOf(at.atZone(java.time.ZoneOffset.UTC).toLocalDate()), d == 1);
            }
        });

        var backup = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(backup).hasStatus(202);
        String backupId = TenantApi.json(backup, "$.id");
        var done = api.get(admin, "/api/tenant/backups/" + backupId);
        assertThat(done).hasStatusOk().bodyJson().extractingPath("$.stats.event_series").isEqualTo(1);
        assertThat(done).hasStatusOk().bodyJson().extractingPath("$.stats.event").isEqualTo(2);

        superuser(jdbc -> jdbc.update("DELETE FROM event_series WHERE id = ?", seriesId));   // la cascada se lleva las ocurrencias
        superuser(jdbc -> assertThat(jdbc.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ?", Integer.class, tenant)).isZero());

        var restore = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restore).hasStatus(202);
        assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(restore, "$.id"))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");

        superuser(jdbc -> {
            assertThat(jdbc.queryForObject("SELECT occurrence_count FROM event_series WHERE id = ? AND tenant_id = ?", Integer.class, seriesId, tenant)).isEqualTo(2);
            assertThat(jdbc.queryForList("SELECT detached FROM event WHERE series_id = ? AND tenant_id = ? ORDER BY series_date", Boolean.class, seriesId, tenant))
                    .containsExactly(false, true);
        });
    }

    @Test
    void backupIncludesEventAndRestoreBringsItBack() {
        // Reloj real: el evento debe caer en la ventana válida (hasta dos años adelante) y lejos del recordatorio de 24 h.
        Instant start = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        String id = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", """
                {"title":"Clase en vivo","startsAt":"%s","durationMinutes":60,"timezone":"America/Guayaquil",
                 "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""".formatted(start)), "$.id");
        // mover el evento sube la secuencia; el recordatorio ya enviado debe sobrevivir al ciclo
        assertThat(api.patch(teacher, "/api/tenant/events/" + id, "{\"startsAt\":\"%s\"}".formatted(start.plus(1, ChronoUnit.DAYS)))).hasStatusOk();
        Timestamp sent = Timestamp.from(start.minus(2, ChronoUnit.DAYS));
        superuser(jdbc -> jdbc.update("UPDATE event SET reminder_sent_at = ? WHERE id = ?", sent, UUID.fromString(id)));

        var backup = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(backup).hasStatus(202);
        String backupId = TenantApi.json(backup, "$.id");
        assertThat(api.get(admin, "/api/tenant/backups/" + backupId)).hasStatusOk().bodyJson().extractingPath("$.stats.event").isEqualTo(1);

        assertThat(api.delete(teacher, "/api/tenant/events/" + id)).hasStatus(204);
        assertThat(api.get(teacher, "/api/tenant/events/" + id)).hasStatus(404);

        var restore = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restore).hasStatus(202);
        assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(restore, "$.id"))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");

        String teacherAfter = api.login("profe", "ClaveUser123");
        var back = api.get(teacherAfter, "/api/tenant/events/" + id);
        assertThat(back).hasStatusOk();
        assertThat(TenantApi.<String>json(back, "$.title")).isEqualTo("Clase en vivo");
        assertThat(TenantApi.<Integer>json(back, "$.sequence")).isEqualTo(1);
        superuser(jdbc -> assertThat(jdbc.queryForObject("SELECT reminder_sent_at FROM event WHERE id = ?", Timestamp.class, UUID.fromString(id)))
                .isEqualTo(sent));
    }

    @Test
    void restoreBringsBackTheAttendanceOfAnEvent() {
        UUID tenant = t.tenantId();
        Instant start = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        UUID eventId = UUID.randomUUID();
        superuser(jdbc -> {
            jdbc.update("""
                    INSERT INTO event (id, tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by)
                    VALUES (?, ?, 'Clase', ?, 60, 'UTC', 'ONLINE', 'https://zoom.us/j/1', ?)""", eventId, tenant, Timestamp.from(start), t.adminUserId());
            jdbc.update("INSERT INTO event_attendance (tenant_id, event_id, user_id, status) VALUES (?, ?, ?, 'GOING')", tenant, eventId, t.adminUserId());
        });

        var backup = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(backup).hasStatus(202);
        String backupId = TenantApi.json(backup, "$.id");
        assertThat(api.get(admin, "/api/tenant/backups/" + backupId)).hasStatusOk().bodyJson().extractingPath("$.stats.event_attendance").isEqualTo(1);

        superuser(jdbc -> jdbc.update("DELETE FROM event WHERE id = ?", eventId));   // la cascada se lleva la respuesta
        superuser(jdbc -> assertThat(jdbc.queryForObject("SELECT count(*) FROM event_attendance WHERE tenant_id = ?", Integer.class, tenant)).isZero());

        var restore = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restore).hasStatus(202);
        assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(restore, "$.id"))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");

        superuser(jdbc -> assertThat(jdbc.queryForObject("SELECT status FROM event_attendance WHERE event_id = ? AND tenant_id = ?", String.class, eventId, tenant))
                .isEqualTo("GOING"));
    }
}
