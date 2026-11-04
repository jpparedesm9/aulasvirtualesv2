package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.calendar.internal.RecordingStore;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.time.Year;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import javax.sql.DataSource;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** API del docente sobre las grabaciones de un evento: ver, reproducir, publicar en el curso y borrar (spec 2026-11-03 §5.6). */
@Import(EventRecordingFlowTest.MemoryStorage.class)
class EventRecordingFlowTest extends AbstractIntegrationTest {
    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired RecordingStore recordings;
    @Autowired Materials materials;
    @Autowired Environment env;
    @Autowired DataSource dataSource;
    @MockitoBean CalendarClock clock;

    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, teacher, student, outsider, otherTeacher, courseId, otherCourseId, sectionId, otherSectionId, eventId;
    UUID teacherId;

    static final String EVENT = """
            {"title":"Clase en vivo","description":"","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","locationUrl":"https://zoom.us/j/123"}""";

    /** Una grabación sembrada: su fila, su asset y el objeto en el almacenamiento. */
    record Seed(UUID recording, UUID asset, String key) { }

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-10-15T12:00:00Z"));
        t = fixtures.provision("evrec");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"REC1\",\"fullName\":\"Grabaciones 1\"}"), "$.id");
        otherCourseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"REC2\",\"fullName\":\"Grabaciones 2\"}"), "$.id");
        teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        api.createUser(admin, "ajena");
        UUID otherTeacherId = UUID.fromString(api.createUser(admin, "profe2"));
        enrol(otherCourseId, otherTeacherId, "teacher");
        enrol(courseId, teacherId, "teacher");
        enrol(courseId, studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        outsider = api.login("ajena", "ClaveUser123");
        otherTeacher = api.login("profe2", "ClaveUser123");
        sectionId = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Semana 1\"}"), "$.id");
        otherSectionId = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourseId + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
        eventId = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT), "$.id");
    }

    // ---- ayudas ----

    private void enrol(String course, UUID userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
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

    /** Una grabación {@code READY} del evento, con su asset de vídeo (fila y objeto), como la deja la importación. */
    private Seed ready(String event, long size) {
        UUID asset = UUID.randomUUID();
        String key = "t/" + t.tenantId() + "/prv/" + Year.now() + "/" + asset;
        superuser(j -> j.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'video/mp4', ?, 'clase.mp4', 'PRIVATE', 'READY', 'COURSE_VIDEO')""", asset, t.tenantId(), key, size));
        storage.put(key, "video/mp4", new byte[] {1, 2, 3});
        UUID id = TenantContext.runAs(t.tenantId(), () -> recordings.insert(new RecordingStore.Row(null, UUID.fromString(event), UUID.randomUUID(),
                UUID.randomUUID(), null, "READY", null, asset, null, size, 3600, Instant.parse("2026-11-03T15:00:00Z"),
                Instant.parse("2026-11-03T16:00:00Z"), null, null, null)));
        return new Seed(id, asset, key);
    }

    private UUID pending(String event, String status) {
        return TenantContext.runAs(t.tenantId(), () -> recordings.insert(new RecordingStore.Row(null, UUID.fromString(event), UUID.randomUUID(),
                UUID.randomUUID(), null, status, null, null, null, null, null, null, null, null, null, null)));
    }

    /** Lo que deja una caída entre publicar en el curso y anotarlo en la grabación: el ítem existe y la fila sigue sin publicar. */
    private UUID publishWithoutLinking(Seed s) {
        var principal = new AuthenticatedPrincipal(teacherId, t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            return TenantContext.runAs(t.tenantId(), () -> materials.publishRecording(UUID.fromString(courseId), UUID.fromString(sectionId),
                    s.asset(), "Clase 1", 5_000, 3600, teacherId));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private String recs(String event) { return "/api/tenant/events/" + event + "/recordings"; }

    private MvcTestResult publish(String token, String event, UUID recording, String section) {
        return api.post(token, recs(event) + "/" + recording + "/publish", "{\"sectionId\":\"%s\",\"title\":\"Clase 1\"}".formatted(section));
    }

    private long videoBytesUsed() {
        return ((Number) TenantApi.json(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota"), "$.videoBytesUsed")).longValue();
    }

    private List<Object> sectionItems(String section) {
        return TenantApi.json(api.get(teacher, "/api/tenant/courses/" + courseId + "/material"), "$.sections[?(@.id=='" + section + "')].items[*].id");
    }

    private Object itemVideo(String itemId, String field) {
        List<Object> v = TenantApi.json(api.get(teacher, "/api/tenant/courses/" + courseId + "/material"),
                "$.sections[*].items[?(@.id=='" + itemId + "')].video." + field);
        return v.isEmpty() ? null : v.get(0);
    }

    private long count(String sql, Object... args) {
        long[] n = new long[1];
        superuser(j -> n[0] = j.queryForObject(sql, Long.class, args));
        return n[0];
    }

    private boolean assetExists(UUID asset) { return count("SELECT count(*) FROM asset WHERE id = ?", asset) == 1; }

    private boolean recordingExists(UUID id) { return count("SELECT count(*) FROM event_recording WHERE id = ?", id) == 1; }

    private UUID publishedItemId(UUID id) {
        UUID[] out = new UUID[1];
        superuser(j -> out[0] = j.queryForObject("SELECT published_item_id FROM event_recording WHERE id = ?", UUID.class, id));
        return out[0];
    }

    // ---- ver ----

    @Test
    void teacherListsRecordingsStudentGets403() {
        Seed first = ready(eventId, 5_000);
        UUID importing = pending(eventId, "IMPORTING");

        var list = api.get(teacher, recs(eventId));

        assertThat(list).hasStatusOk();
        assertThat(list.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(TenantApi.<List<Object>>json(list, "$[*].id")).containsExactly(first.recording().toString(), importing.toString());
        assertThat(TenantApi.<String>json(list, "$[0].status")).isEqualTo("READY");
        assertThat(TenantApi.<Integer>json(list, "$[0].durationSeconds")).isEqualTo(3600);
        assertThat(TenantApi.<Integer>json(list, "$[0].sizeBytes")).isEqualTo(5_000);
        assertThat(TenantApi.<String>json(list, "$[0].startedAt")).isEqualTo("2026-11-03T15:00:00Z");
        assertThat(TenantApi.<Object>json(list, "$[0].publishedItemId")).isNull();
        assertThat(TenantApi.<String>json(list, "$[1].status")).isEqualTo("IMPORTING");
        assertThat(api.get(student, recs(eventId))).hasStatus(403);
        assertThat(api.get(admin, recs(eventId))).hasStatusOk();
    }

    @Test
    void outsiderGets404() {
        Seed s = ready(eventId, 5_000);
        assertThat(api.get(outsider, recs(eventId))).hasStatus(404);
        assertThat(api.get(outsider, recs(eventId) + "/" + s.recording() + "/playback")).hasStatus(404);
        assertThat(publish(outsider, eventId, s.recording(), sectionId)).hasStatus(404);
        assertThat(api.delete(outsider, recs(eventId) + "/" + s.recording())).hasStatus(404);
        assertThat(api.get(teacher, recs(UUID.randomUUID().toString()))).hasStatus(404);
    }

    @Test
    void playbackReturnsSignedUrlOnlyWhenReady() {
        Seed s = ready(eventId, 5_000);
        UUID importing = pending(eventId, "IMPORTING");

        var ok = api.get(teacher, recs(eventId) + "/" + s.recording() + "/playback");

        assertThat(ok).hasStatusOk();
        assertThat(ok.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(TenantApi.<String>json(ok, "$.url")).contains(s.key());
        assertThat(TenantApi.<String>json(ok, "$.expiresAt")).isNotBlank();
        var notReady = api.get(teacher, recs(eventId) + "/" + importing + "/playback");
        assertThat(notReady).hasStatus(409);
        assertThat(TenantApi.<String>json(notReady, "$.code")).isEqualTo("RECORDING_NOT_READY");
        assertThat(api.get(student, recs(eventId) + "/" + s.recording() + "/playback")).hasStatus(403);
        assertThat(api.get(teacher, recs(eventId) + "/" + UUID.randomUUID() + "/playback")).hasStatus(404);
    }

    @Test
    void aRecordingOfAnotherEventIs404() {
        String other = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", EVENT), "$.id");
        Seed s = ready(other, 5_000);
        assertThat(api.get(teacher, recs(eventId) + "/" + s.recording() + "/playback")).hasStatus(404);
        assertThat(publish(teacher, eventId, s.recording(), sectionId)).hasStatus(404);
        assertThat(api.delete(teacher, recs(eventId) + "/" + s.recording())).hasStatus(404);
        assertThat(recordingExists(s.recording())).isTrue();
    }

    // ---- publicar ----

    @Test
    void publishCreatesS3VideoItemReadyInSection() {
        Seed s = ready(eventId, 5_000);
        long before = videoBytesUsed();

        var r = publish(teacher, eventId, s.recording(), sectionId);

        assertThat(r).hasStatus(201);
        String itemId = TenantApi.json(r, "$.itemId");
        assertThat(sectionItems(sectionId)).containsExactly(itemId);
        assertThat(itemVideo(itemId, "provider")).isEqualTo("S3");
        assertThat(itemVideo(itemId, "status")).isEqualTo("READY");
        assertThat(publishedItemId(s.recording())).hasToString(itemId);
        assertThat(videoBytesUsed()).isEqualTo(before + 5_000);
        assertThat(TenantApi.<String>json(api.get(teacher, recs(eventId)), "$[0].publishedItemId")).isEqualTo(itemId);
        assertThat(count("SELECT count(*) FROM media_video WHERE asset_id = ? AND provider = 'S3' AND status = 'READY'", s.asset())).isEqualTo(1);
    }

    @Test
    void publishTwiceIs409() {
        Seed s = ready(eventId, 5_000);
        assertThat(publish(teacher, eventId, s.recording(), sectionId)).hasStatus(201);

        var again = publish(teacher, eventId, s.recording(), sectionId);

        assertThat(again).hasStatus(409);
        assertThat(TenantApi.<String>json(again, "$.code")).isEqualTo("RECORDING_ALREADY_PUBLISHED");
        assertThat(sectionItems(sectionId)).hasSize(1);
        assertThat(videoBytesUsed()).isEqualTo(5_000);
    }

    @Test
    void concurrentPublishCreatesExactlyOneItem() throws Exception {
        Seed s = ready(eventId, 5_000);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier together = new CyclicBarrier(2);
        try {
            List<Future<MvcTestResult>> calls = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                calls.add(pool.submit(() -> {
                    together.await();   // las dos salen a la vez
                    return publish(teacher, eventId, s.recording(), sectionId);
                }));
            }
            List<Integer> statuses = new ArrayList<>();
            List<String> codes = new ArrayList<>();
            for (Future<MvcTestResult> f : calls) {
                MvcTestResult r = f.get();
                statuses.add(r.getResponse().getStatus());
                if (r.getResponse().getStatus() == 409) codes.add(TenantApi.json(r, "$.code"));
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
            assertThat(codes).containsExactly("RECORDING_ALREADY_PUBLISHED");
        } finally {
            pool.shutdownNow();
        }
        assertThat(sectionItems(sectionId)).hasSize(1);
        assertThat(count("SELECT count(*) FROM media_video WHERE asset_id = ?", s.asset())).isEqualTo(1);
        assertThat(publishedItemId(s.recording())).hasToString(sectionItems(sectionId).get(0).toString());
        assertThat(videoBytesUsed()).isEqualTo(5_000);
    }

    @Test
    void publishHealsARecordingWhoseItemWasNeverLinked() {
        Seed s = ready(eventId, 5_000);
        UUID orphanItem = publishWithoutLinking(s);
        assertThat(publishedItemId(s.recording())).isNull();

        var r = publish(teacher, eventId, s.recording(), sectionId);

        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<String>json(r, "$.itemId")).isEqualTo(orphanItem.toString());
        assertThat(publishedItemId(s.recording())).isEqualTo(orphanItem);
        assertThat(sectionItems(sectionId)).containsExactly(orphanItem.toString());
        assertThat(videoBytesUsed()).isEqualTo(5_000);
        assertThat(recordings.setPublished(s.recording(), UUID.randomUUID())).as("ya publicada: no se vuelve a anotar").isFalse();
        assertThat(publishedItemId(s.recording())).isEqualTo(orphanItem);
    }

    @Test
    void publishInstitutionEventIs409() {
        String institution = TenantApi.json(api.post(admin, "/api/tenant/events", EVENT), "$.id");
        Seed s = ready(institution, 5_000);

        var r = publish(admin, institution, s.recording(), sectionId);

        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("EVENT_WITHOUT_COURSE");
        assertThat(sectionItems(sectionId)).isEmpty();
        assertThat(api.get(teacher, recs(institution))).hasStatus(403);
    }

    @Test
    void publishIntoOtherCourseSectionIs404() {
        Seed s = ready(eventId, 5_000);

        assertThat(publish(teacher, eventId, s.recording(), otherSectionId)).hasStatus(404);
        assertThat(publish(teacher, eventId, s.recording(), UUID.randomUUID().toString())).hasStatus(404);

        assertThat(publishedItemId(s.recording())).isNull();
        assertThat(count("SELECT count(*) FROM media_video WHERE asset_id = ?", s.asset())).isZero();
    }

    @Test
    void notReadyCannotBePublished() {
        UUID importing = pending(eventId, "IMPORTING");
        UUID failed = pending(eventId, "FAILED");

        for (UUID id : List.of(importing, failed)) {
            var r = publish(teacher, eventId, id, sectionId);
            assertThat(r).hasStatus(409);
            assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("RECORDING_NOT_READY");
        }
        assertThat(sectionItems(sectionId)).isEmpty();
    }

    @Test
    void studentCannotPublishAndTheBodyIsValidated() {
        Seed s = ready(eventId, 5_000);
        assertThat(publish(student, eventId, s.recording(), sectionId)).hasStatus(403);
        assertThat(api.post(teacher, recs(eventId) + "/" + s.recording() + "/publish", "{\"sectionId\":\"" + sectionId + "\",\"title\":\" \"}")).hasStatus(422);
        assertThat(api.post(teacher, recs(eventId) + "/" + s.recording() + "/publish", "{\"title\":\"x\"}")).hasStatus(422);
    }

    // ---- borrar ----

    @Test
    void deletePublishedIs409() {
        Seed s = ready(eventId, 5_000);
        assertThat(publish(teacher, eventId, s.recording(), sectionId)).hasStatus(201);

        var r = api.delete(teacher, recs(eventId) + "/" + s.recording());

        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("RECORDING_PUBLISHED");
        assertThat(recordingExists(s.recording())).isTrue();
        assertThat(assetExists(s.asset())).isTrue();
    }

    @Test
    void deleteUnpublishedRemovesAssetToo() {
        Seed s = ready(eventId, 5_000);

        assertThat(api.delete(student, recs(eventId) + "/" + s.recording())).hasStatus(403);
        assertThat(api.delete(teacher, recs(eventId) + "/" + s.recording())).hasStatus(204);

        assertThat(recordingExists(s.recording())).isFalse();
        assertThat(assetExists(s.asset())).isFalse();
        assertThat(storage.exists(s.key())).as("el objeto se borra tras el commit").isFalse();
        assertThat(api.delete(teacher, recs(eventId) + "/" + s.recording())).hasStatus(404);
    }

    @Test
    void deleteAFailedRecordingRemovesJustTheRow() {
        UUID failed = pending(eventId, "FAILED");

        assertThat(api.delete(teacher, recs(eventId) + "/" + failed)).hasStatus(204);

        assertThat(recordingExists(failed)).isFalse();
    }

    @Test
    void deleteIsRefusedWhileTheRecordingIsStillBeingProcessed() {
        for (String status : List.of("RECORDING", "UPLOADING", "IMPORTING")) {
            UUID id = pending(eventId, status);

            var r = api.delete(teacher, recs(eventId) + "/" + id);

            assertThat(r).as(status).hasStatus(409);
            assertThat(TenantApi.<String>json(r, "$.code")).as(status).isEqualTo("RECORDING_NOT_READY");
            assertThat(recordingExists(id)).as(status).isTrue();
        }
    }

    @Test
    void deleteWhenAVideoAlreadyUsesTheAssetIsConflict() {
        // un publicado que no llegó a anotarse en la fila (caída entre ambos pasos): el asset sigue siendo el vídeo de un ítem
        Seed s = ready(eventId, 5_000);
        superuser(j -> j.update("""
                INSERT INTO media_video(id, tenant_id, provider, external_id, asset_id, title, status, size_bytes, declared_size_bytes)
                VALUES (?, ?, 'S3', ?, ?, 'V', 'READY', 5000, 5000)""", UUID.randomUUID(), t.tenantId(), UUID.randomUUID().toString(), s.asset()));

        var r = api.delete(teacher, recs(eventId) + "/" + s.recording());

        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("RECORDING_PUBLISHED");
        assertThat(recordingExists(s.recording())).isTrue();
        assertThat(assetExists(s.asset())).isTrue();
    }

    @Test
    void deletingTheCourseVideoDropsTheRecording() {
        Seed s = ready(eventId, 5_000);
        String itemId = TenantApi.json(publish(teacher, eventId, s.recording(), sectionId), "$.itemId");

        assertThat(api.delete(teacher, "/api/tenant/items/" + itemId)).hasStatus(204);

        assertThat(recordingExists(s.recording())).isFalse();
        assertThat(assetExists(s.asset())).isFalse();
        assertThat(TenantApi.<List<Object>>json(api.get(teacher, recs(eventId)), "$[*].id")).isEmpty();
        assertThat(videoBytesUsed()).isZero();
    }

    @Test
    void deletingTheEventDeletesUnpublishedAssetsAndKeepsPublishedVideos() {
        Seed published = ready(eventId, 5_000);
        Seed unpublished = ready(eventId, 7_000);
        UUID importing = pending(eventId, "IMPORTING");
        String itemId = TenantApi.json(publish(teacher, eventId, published.recording(), sectionId), "$.itemId");

        assertThat(api.delete(teacher, "/api/tenant/events/" + eventId)).hasStatus(204);

        assertThat(recordingExists(unpublished.recording())).isFalse();
        assertThat(assetExists(unpublished.asset())).as("sin publicar: el asset se va con el evento").isFalse();
        assertThat(storage.exists(unpublished.key())).isFalse();
        assertThat(recordingExists(importing)).isFalse();
        assertThat(recordingExists(published.recording())).as("la fila cae con el evento").isFalse();
        assertThat(assetExists(published.asset())).as("publicada: el asset es del vídeo del curso").isTrue();
        assertThat(storage.exists(published.key())).isTrue();
        assertThat(sectionItems(sectionId)).containsExactly(itemId);
        assertThat(itemVideo(itemId, "status")).isEqualTo("READY");
        assertThat(videoBytesUsed()).isEqualTo(5_000);
    }

    @Test
    void deletingASeriesDeletesTheUnpublishedAssetsOfEveryOccurrence() {
        List<String> ids = createSeries();
        List<Seed> seeds = ids.stream().map(id -> ready(id, 1_000)).toList();

        assertThat(api.delete(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=ALL")).hasStatus(204);

        for (Seed s : seeds) {
            assertThat(recordingExists(s.recording())).isFalse();
            assertThat(assetExists(s.asset())).isFalse();
            assertThat(storage.exists(s.key())).isFalse();
        }
    }

    @Test
    void aTeacherOfAnotherCourseNeverGetsAnythingOfTheRecordings() {
        Seed s = ready(eventId, 5_000);
        String base = recs(eventId) + "/" + s.recording();

        assertThat(api.get(otherTeacher, recs(eventId))).hasStatus(404);
        assertThat(api.get(otherTeacher, base + "/playback")).hasStatus(404);
        assertThat(publish(otherTeacher, eventId, s.recording(), otherSectionId)).hasStatus(404);
        assertThat(api.delete(otherTeacher, base)).hasStatus(404);

        assertThat(recordingExists(s.recording())).isTrue();
        assertThat(publishedItemId(s.recording())).isNull();
        assertThat(assetExists(s.asset())).isTrue();
    }

    @Test
    void deletingTheEventWhoseAssetAlreadyBacksACourseVideoStillDeletesTheEvent() {
        Seed s = ready(eventId, 5_000);
        UUID itemId = publishWithoutLinking(s);
        assertThat(publishedItemId(s.recording())).isNull();

        assertThat(api.delete(teacher, "/api/tenant/events/" + eventId)).hasStatus(204);

        assertThat(api.get(teacher, "/api/tenant/events/" + eventId)).hasStatus(404);
        assertThat(recordingExists(s.recording())).isFalse();
        assertThat(assetExists(s.asset())).as("es el vídeo de un curso: se queda").isTrue();
        assertThat(storage.exists(s.key())).isTrue();
        assertThat(sectionItems(sectionId)).containsExactly(itemId.toString());
        assertThat(videoBytesUsed()).isEqualTo(5_000);
    }

    @Test
    void deleteEventScopeThisDeletesOnlyThatOccurrencesUnpublishedAssets() {
        List<String> ids = createSeries();
        List<Seed> seeds = ids.stream().map(id -> ready(id, 1_000)).toList();

        assertThat(api.delete(teacher, "/api/tenant/events/" + ids.get(1) + "?scope=THIS")).hasStatus(204);

        assertThat(recordingExists(seeds.get(1).recording())).isFalse();
        assertThat(assetExists(seeds.get(1).asset())).isFalse();
        assertThat(storage.exists(seeds.get(1).key())).isFalse();
        for (int i : new int[] {0, 2}) {
            assertThat(recordingExists(seeds.get(i).recording())).isTrue();
            assertThat(assetExists(seeds.get(i).asset())).isTrue();
        }
    }

    private List<String> createSeries() {
        String series = EVENT.replace("\"locationUrl\":\"https://zoom.us/j/123\"", "\"locationUrl\":\"https://zoom.us/j/123\",\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}");
        assertThat(api.post(teacher, "/api/tenant/courses/" + courseId + "/events", series)).hasStatus(201);
        List<String> ids = TenantApi.json(api.get(teacher, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z&courseId=" + courseId),
                "$.events[?(@.series != null)].id");
        assertThat(ids).hasSize(3);
        return ids;
    }
}
