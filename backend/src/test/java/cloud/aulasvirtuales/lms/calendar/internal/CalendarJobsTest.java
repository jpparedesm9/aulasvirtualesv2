package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class CalendarJobsTest extends AbstractIntegrationTest {
    @Autowired CalendarJobs jobs; @Autowired EventStore store; @Autowired TestFixtures fixtures; @Autowired MockMvcTester mvc;
    @MockitoBean Notifications notifications;
    // El alta por la API también lee el reloj del calendario; se fija para que la prueba no dependa de la hora real.
    @MockitoBean CalendarClock clock;

    @BeforeEach
    void pinClock() { when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z")); }

    @Test
    void remindsOnceWithinLeadAndLinksToTheInstitutionCalendar() {
        var t = fixtures.provision("cj");
        Instant now = Instant.parse("2026-11-02T15:00:00Z");
        TenantContext.runAs(t.tenantId(), () -> {
            UUID soon = store.insert(new EventStore.Row(null, null, "Reunión general", "", now.plus(Duration.ofHours(23)), 60, "UTC", "ONLINE",
                    "https://meet.google.com/x", null, null, t.adminUserId(), null, null, 0, null, null, null, false, null, null, null, null, null));
            jobs.tick(now);
            jobs.tick(now);
            var captor = ArgumentCaptor.forClass(NotificationRequest.class);
            verify(notifications, times(1)).publish(captor.capture());
            assertThat(captor.getValue().type()).isEqualTo("event.reminder");
            assertThat(captor.getValue().recipients()).contains(t.adminUserId());
            assertThat(captor.getValue().link()).isEqualTo("/calendar?evento=" + soon);
            assertThat(captor.getValue().params().get(0)).isEqualTo("Reunión general");
            assertThat(captor.getValue().params().get(1)).isEqualTo("3 nov 2026, 14:00 (UTC)");
            assertThat(captor.getValue().params().get(2)).isEqualTo("en línea");
            assertThat(store.find(soon).orElseThrow().reminderSentAt()).isEqualTo(now);
        });
    }

    @Test
    void courseEventReachesEnrolledOnlyAndNotWhenCourseHidden() {
        var t = fixtures.provision("cj2");
        var api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CJ1\",\"fullName\":\"Recordatorios 1\"}"), "$.id");
        UUID course = UUID.fromString(courseId);
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        UUID outsiderId = UUID.fromString(api.createUser(admin, "ajeno"));
        enrol(api, admin, courseId, teacherId, "teacher");
        enrol(api, admin, courseId, studentId, "student");
        clearInvocations(notifications); // lo que haya avisado el alta (matrículas…) no cuenta

        Instant now = Instant.parse("2026-11-02T15:00:00Z");
        UUID first = TenantContext.runAs(t.tenantId(), () -> {
            UUID id = store.insert(courseEvent(course, "Clase en vivo", now.plus(Duration.ofHours(2)), teacherId));
            jobs.tick(now);
            return id;
        });
        NotificationRequest visible = lastReminder();
        assertThat(visible.recipients()).containsExactlyInAnyOrder(teacherId, studentId).doesNotContain(outsiderId);
        assertThat(visible.courseId()).isEqualTo(course);
        assertThat(visible.link()).isEqualTo("/courses/" + course + "?tab=calendar&evento=" + first);
        assertThat(visible.params().get(1)).isEqualTo("2 nov 2026, 12:00 (America/Guayaquil)");

        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}")).hasStatusOk();
        clearInvocations(notifications);
        TenantContext.runAs(t.tenantId(), () -> {
            store.insert(courseEvent(course, "Tutoría", now.plus(Duration.ofHours(5)), teacherId));
            jobs.tick(now);
        });
        // El profesor tiene course:viewhidden: el curso oculto no se le esconde y sigue recibiendo el aviso; la alumna no.
        assertThat(lastReminder().recipients()).containsExactly(teacherId);
    }

    @Test
    void movingAnAlreadyRemindedEventReArmsTheReminderWithTheNewTime() {
        var t = fixtures.provision("cj3");
        var api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        Instant now = clock.now(); // 2026-10-15T12:00:00Z, el mismo reloj que usa el PATCH
        UUID id = TenantContext.runAs(t.tenantId(), () -> {
            UUID e = store.insert(new EventStore.Row(null, null, "Reunión general", "", now.plus(Duration.ofHours(2)), 60, "UTC", "ONLINE",
                    "https://meet.google.com/x", null, null, t.adminUserId(), null, null, 0, null, null, null, false, null, null, null, null, null));
            jobs.tick(now);
            return e;
        });
        assertThat(lastReminder().params().get(1)).isEqualTo("15 oct 2026, 14:00 (UTC)");
        clearInvocations(notifications);

        // Se adelanta una hora, aún dentro de las 24 h: el recordatorio ya enviado queda desarmado…
        assertThat(api.patch(admin, "/api/tenant/events/" + id, "{\"startsAt\":\"2026-10-15T13:00:00Z\"}")).hasStatusOk();
        TenantContext.runAs(t.tenantId(), () -> assertThat(store.find(id).orElseThrow().reminderSentAt()).isNull());
        // …y la siguiente pasada lo reenvía con la hora nueva.
        TenantContext.runAs(t.tenantId(), () -> jobs.tick(now));
        NotificationRequest again = lastReminder();
        assertThat(again.params().get(1)).isEqualTo("15 oct 2026, 13:00 (UTC)");
        assertThat(again.recipients()).contains(t.adminUserId());

        // Cambiar solo el título no vuelve a avisar.
        clearInvocations(notifications);
        assertThat(api.patch(admin, "/api/tenant/events/" + id, "{\"title\":\"Reunión general (sala 2)\"}")).hasStatusOk();
        TenantContext.runAs(t.tenantId(), () -> {
            assertThat(store.find(id).orElseThrow().reminderSentAt()).isNotNull();
            jobs.tick(now);
        });
        verify(notifications, org.mockito.Mockito.never()).publish(org.mockito.ArgumentMatchers.argThat(r -> "event.reminder".equals(r.type())));
    }

    @Test
    void noReminderForAnEventOfAReadOnlyCourseAndItStaysPending() {
        var t = fixtures.provision("cj4");
        var api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CJ4\",\"fullName\":\"Recordatorios 4\"}"), "$.id");
        UUID course = UUID.fromString(courseId);
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        enrol(api, admin, courseId, teacherId, "teacher");
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Cierre\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        Instant now = Instant.parse("2026-11-02T15:00:00Z");
        UUID id = TenantContext.runAs(t.tenantId(), () -> store.insert(courseEvent(course, "Clase final", now.plus(Duration.ofHours(2)), teacherId)));
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"CLOSED\"}")).hasStatusOk();
        clearInvocations(notifications);

        TenantContext.runAs(t.tenantId(), () -> jobs.tick(now));
        verify(notifications, org.mockito.Mockito.never()).publish(org.mockito.ArgumentMatchers.argThat(r -> "event.reminder".equals(r.type())));
        TenantContext.runAs(t.tenantId(), () -> assertThat(store.find(id).orElseThrow().reminderSentAt()).isNull());

        // reabierto dentro de la ventana, el aviso sale en la pasada siguiente
        assertThat(api.put(admin, "/api/tenant/periods/" + period + "/status", "{\"status\":\"ACTIVE\"}")).hasStatusOk();
        TenantContext.runAs(t.tenantId(), () -> jobs.tick(now));
        assertThat(lastReminder().recipients()).contains(teacherId);
        TenantContext.runAs(t.tenantId(), () -> assertThat(store.find(id).orElseThrow().reminderSentAt()).isEqualTo(now));
    }

    private static EventStore.Row courseEvent(UUID courseId, String title, Instant startsAt, UUID by) {
        return new EventStore.Row(null, courseId, title, "", startsAt, 60, "America/Guayaquil", "ONLINE", "https://zoom.us/j/1",
                null, null, by, null, null, 0, null, null, null, false, null, null, null, null, null);
    }

    private NotificationRequest lastReminder() {
        var captor = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notifications, atLeastOnce()).publish(captor.capture());
        List<NotificationRequest> reminders = captor.getAllValues().stream().filter(r -> "event.reminder".equals(r.type())).toList();
        assertThat(reminders).hasSize(1);
        return reminders.get(0);
    }

    /** Matrícula manual, literal de EventFlowTest.enrol. */
    private static void enrol(TenantApi api, String admin, String courseId, UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }
}
