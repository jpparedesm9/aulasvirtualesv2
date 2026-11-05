package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.calendar.internal.RecordingStore;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.time.Year;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Unidad (sección) del evento: crear, cambiar y quitar, series con «Todos», visibilidad de una en borrador y grabación publicada en ella. */
@Import(EventSectionFlowTest.MemoryStorage.class)
class EventSectionFlowTest extends AbstractIntegrationTest {
    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired RecordingStore recordings;
    @Autowired Environment env;
    @MockitoBean CalendarClock clock;
    final List<UUID> tenants = new ArrayList<>();
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, courseId, otherCourseId, unit, draft, foreignUnit;

    static final String EVENT = """
            {"title":"Clase en vivo","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"%s}""";
    static final String WEEKLY = """
            {"title":"Clase semanal","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,"timezone":"America/Guayaquil",
             "locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123",
             "recurrence":{"freq":"WEEKLY","interval":1,"weekdays":["TU"],"count":4}%s}""";
    static final String RANGE = "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z";

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("evsec");
        tenants.add(t.tenantId());
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"US1\",\"fullName\":\"Unidades 1\"}"), "$.id");
        otherCourseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"US2\",\"fullName\":\"Unidades 2\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        unit = section(courseId, "Unidad 1");
        assertThat(api.put(teacher, "/api/tenant/sections/" + unit + "/publication", "{\"status\":\"PUBLISHED\"}")).hasStatusOk();
        draft = section(courseId, "Unidad 2");                    // nace en borrador
        foreignUnit = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourseId + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
    }

    @AfterEach
    void cleanUp() {
        for (UUID id : tenants) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", id));
    }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try { work.accept(new JdbcTemplate(ds)); } finally { ds.destroy(); }
    }

    private void enrol(UUID userId, String roleCode) {
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, roleCode))).hasStatus(201);
    }

    private String section(String course, String title) {
        return TenantApi.json(api.post(teacher, "/api/tenant/courses/" + course + "/sections", "{\"title\":\"%s\"}".formatted(title)), "$.id");
    }

    private static String withSection(String sectionId) { return ",\"section\":{\"sectionId\":\"%s\"}".formatted(sectionId); }
    private String events() { return "/api/tenant/courses/" + courseId + "/events"; }
    private static String event(String id) { return "/api/tenant/events/" + id; }

    private List<String> sectionsOfSeries(String eventId) {
        List<String> out = new ArrayList<>();
        superuser(j -> j.queryForList("""
                SELECT section_id::text AS s FROM event WHERE series_id = (SELECT series_id FROM event WHERE id = ?::uuid) ORDER BY starts_at""",
                eventId).forEach(m -> out.add((String) m.get("s"))));
        return out;
    }

    @Test
    void createInCourseWithSectionReturnsSectionView() {
        var r = api.post(teacher, events(), EVENT.formatted(withSection(unit)));
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<String>json(r, "$.section.id")).isEqualTo(unit);
        assertThat(TenantApi.<String>json(r, "$.section.title")).isEqualTo("Unidad 1");
        assertThat(TenantApi.<Integer>json(r, "$.section.position")).isNotNull();
        String id = TenantApi.json(r, "$.id");
        assertThat(TenantApi.<String>json(api.get(teacher, event(id)), "$.section.title")).isEqualTo("Unidad 1");
        assertThat(TenantApi.<Object>json(api.post(teacher, events(), EVENT.formatted("")), "$.section")).isNull();
    }

    @Test
    void institutionEventRejectsSection() {
        assertThat(api.post(admin, "/api/tenant/events", EVENT.formatted(withSection(unit)))).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        superuser(j -> assertThat(j.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ?", Integer.class, t.tenantId())).isZero());
    }

    @Test
    void sectionOfAnotherCourseRejected() {
        assertThat(api.post(teacher, events(), EVENT.formatted(withSection(foreignUnit)))).hasStatus(422);
        assertThat(api.post(teacher, events(), EVENT.formatted(withSection(UUID.randomUUID().toString())))).hasStatus(422);
        assertThat(api.post(teacher, events(), WEEKLY.formatted(withSection(foreignUnit)))).hasStatus(422);
        String id = TenantApi.json(api.post(teacher, events(), EVENT.formatted("")), "$.id");
        assertThat(api.patch(teacher, event(id), "{" + withSection(foreignUnit).substring(1) + "}")).hasStatus(422);
        superuser(j -> assertThat(j.queryForObject("SELECT count(*) FROM event WHERE tenant_id = ? AND section_id IS NOT NULL", Integer.class,
                t.tenantId())).isZero());
    }

    @Test
    void updateWithNullSectionClearsAndAbsentKeeps() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT.formatted("")), "$.id");
        var set = api.patch(teacher, event(id), "{" + withSection(unit).substring(1) + "}");
        assertThat(set).hasStatusOk();
        assertThat(TenantApi.<String>json(set, "$.section.id")).isEqualTo(unit);
        var kept = api.patch(teacher, event(id), "{\"title\":\"x\"}");
        assertThat(kept).hasStatusOk();
        assertThat(TenantApi.<String>json(kept, "$.section.id")).isEqualTo(unit);
        var cleared = api.patch(teacher, event(id), "{\"section\":{\"sectionId\":null}}");
        assertThat(cleared).hasStatusOk();
        assertThat(TenantApi.<Object>json(cleared, "$.section")).isNull();
        assertThat(TenantApi.<Object>json(api.patch(teacher, event(id), "{\"title\":\"y\"}"), "$.section")).isNull();
    }

    @Test
    void seriesUpdateAllPropagatesSection() {
        String first = TenantApi.json(api.post(teacher, events(), WEEKLY.formatted(withSection(unit))), "$.id");
        assertThat(sectionsOfSeries(first)).containsExactly(unit, unit, unit, unit);
        List<String> ids = TenantApi.json(api.get(teacher, RANGE), "$.events[*].id");
        assertThat(ids).hasSize(4);
        assertThat(api.patch(teacher, event(ids.get(2)) + "?scope=THIS", "{\"title\":\"Repaso\"}")).hasStatusOk();   // desprendida
        when(clock.now()).thenReturn(Instant.parse("2026-11-09T12:00:00Z"));                                           // la primera ya pasó
        var r = api.patch(teacher, event(ids.get(1)) + "?scope=ALL", "{" + withSection(draft).substring(1) + "}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.section.id")).isEqualTo(draft);
        // la pasada conserva la suya; la desprendida (futura) también, como el título; la editada y la futura enganchada reciben la nueva
        assertThat(sectionsOfSeries(first)).containsExactly(unit, draft, unit, draft);
    }

    @Test
    void studentDoesNotSeeDraftSectionOnEvent() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT.formatted(withSection(draft))), "$.id");
        assertThat(TenantApi.<String>json(api.get(teacher, event(id)), "$.section.id")).isEqualTo(draft);
        var seen = api.get(student, event(id));
        assertThat(seen).hasStatusOk();
        assertThat(TenantApi.<Object>json(seen, "$.section")).isNull();
        String published = TenantApi.json(api.post(teacher, events(), EVENT.formatted(withSection(unit))), "$.id");
        assertThat(TenantApi.<String>json(api.get(student, event(published)), "$.section.id")).isEqualTo(unit);
    }

    @Test
    void rangeAndUpcomingCarrySection() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT.formatted(withSection(unit))), "$.id");
        var range = api.get(student, RANGE + "&courseId=" + courseId);
        assertThat(TenantApi.<List<String>>json(range, "$.events[?(@.id=='" + id + "')].section.title")).containsExactly("Unidad 1");
        var upcoming = api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming");
        assertThat(TenantApi.<List<String>>json(upcoming, "$.events[?(@.id=='" + id + "')].section.id")).containsExactly(unit);
    }

    @Test
    void publishRecordingDefaultsToEventSection() {
        String id = TenantApi.json(api.post(teacher, events(), EVENT.formatted(withSection(unit))), "$.id");
        UUID recording = readyRecording(id);
        var r = api.post(teacher, event(id) + "/recordings/" + recording + "/publish", "{\"title\":\"Clase 1\"}");
        assertThat(r).hasStatus(201);
        String itemId = TenantApi.json(r, "$.itemId");
        var material = api.get(teacher, "/api/tenant/courses/" + courseId + "/material");
        assertThat(TenantApi.<List<String>>json(material, "$.sections[?(@.id=='" + unit + "')].items[*].id")).containsExactly(itemId);
        assertThat(TenantApi.<List<String>>json(material, "$.sections[*].items[?(@.id=='" + itemId + "')].block")).containsExactly("LIVE");
        // sin unidad en el evento ni en el cuerpo: 422
        String bare = TenantApi.json(api.post(teacher, events(), EVENT.formatted("")), "$.id");
        assertThat(api.post(teacher, event(bare) + "/recordings/" + readyRecording(bare) + "/publish", "{\"title\":\"Clase 2\"}")).hasStatus(422);
    }

    /** Una grabación {@code READY} del evento, con su asset de vídeo (fila y objeto), como la deja la importación. */
    private UUID readyRecording(String event) {
        UUID asset = UUID.randomUUID();
        String key = "t/" + t.tenantId() + "/prv/" + Year.now() + "/" + asset;
        superuser(j -> j.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'video/mp4', 5000, 'clase.mp4', 'PRIVATE', 'READY', 'COURSE_VIDEO')""", asset, t.tenantId(), key));
        storage.put(key, "video/mp4", new byte[] {1, 2, 3});
        return TenantContext.runAs(t.tenantId(), () -> recordings.insert(new RecordingStore.Row(null, UUID.fromString(event), UUID.randomUUID(),
                UUID.randomUUID(), null, "READY", null, asset, null, 5000L, 3600, Instant.parse("2026-11-03T15:00:00Z"),
                Instant.parse("2026-11-03T16:00:00Z"), null, null, null)));
    }
}
