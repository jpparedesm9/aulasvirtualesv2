package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.context.event.RecordApplicationEvents;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class VideoStatusFlowTest extends VideoServiceFlowSupport {

    @Autowired Videos videos;
    @Autowired ApplicationEvents events;
    @Autowired MaterialService material;

    void refresh(String itemId) {
        UUID videoId = UUID.fromString(ownVideoIdOf(itemId));
        TenantContext.runAs(t.tenantId(), () -> videos.refreshFromProvider(videoId));
    }

    /** The service reports the video as ready: 30 s and 500 bytes of renditions, no analysis. */
    void readyInService(String itemId) { serviceReports(itemId, "ready", 30.0, 500L); }

    void serviceReports(String itemId, String status, Double durationSec, Long bytes) {
        String vid = serviceIdOf(itemId);
        service.setStatus(vid, status, durationSec, bytes);
        service.setAnalysis(vid, null, null);
    }

    @Test
    void refreshReadsTheServiceAndMapsItsStatuses() {
        String s = section("Vídeos");
        String item = serviceVideoItem(s, "clase.mp4", 1_000);
        serviceReports(item, "processing", null, null);
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");

        serviceReports(item, "ready", 125.0, 9_000L);
        refresh(item);
        var view = getMaterial(teacher, false);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].video.status").isEqualTo("READY");
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].video.durationSeconds").isEqualTo(125);

        String other = serviceVideoItem(s, "otra.mp4", 10);
        serviceReports(other, "failed", null, null);
        refresh(other);
        assertThat(videoStatusOf(other)).isEqualTo("FAILED");
    }

    @Test
    void failedVideosReleaseTheirReservation() {
        String s = section("Vídeos");
        String item = serviceVideoItem(s, "clase.mp4", 600);
        assertThat(videoBytesUsed()).isEqualTo(600);
        serviceReports(item, "failed", null, null);
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
        assertThat(videoBytesUsed()).isZero();

        String ready = serviceVideoItem(s, "lista.mp4", 600);
        serviceReports(ready, "ready", 60.0, 9_000L);
        refresh(ready);
        assertThat(videoBytesUsed()).isEqualTo(9_600);           // the declared source plus the renditions the service reports
    }

    @Test
    void aVideoTheServiceNoLongerKnowsBecomesFailed() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        service.reset();
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
        assertThat(stored(ownVideoIdOf(item), "error")).isEqualTo("remote-not-found");
    }

    @Test
    void anUnknownServiceStatusChangesNothing() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        serviceReports(item, "something-new", 30.0, 500L);
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("CREATED");
        assertThat(stored(ownVideoIdOf(item), "error")).isNull();
        assertThat(events.stream(VideoStatusChanged.class).count()).isZero();
    }

    @Test
    void aReadyVideoIsNeverDowngraded() {
        String item = serviceVideoItem(section("Vídeos"), "clase.mp4", 10);
        readyInService(item);
        refresh(item);
        String readyAt = stored(ownVideoIdOf(item), "updated_at");
        serviceReports(item, "processing", null, null);          // re-encoding (or a late notice): still ready
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(stored(ownVideoIdOf(item), "updated_at")).isEqualTo(readyAt);   // not even touched
        serviceReports(item, "failed", null, null);
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        service.reset();                                         // 404 (e.g. another project configured): still ready
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(videoBytesUsed()).isEqualTo(510);
        assertThat(events.stream(VideoStatusChanged.class).count()).isEqualTo(1);
    }

    @Test
    void publishWhenReadyPublishesTheItemOnceTheVideoIsReady() {
        String s = section("Vídeos");
        String item = serviceVideoItem(s, "clase.mp4", 10);
        var on = api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}");
        assertThat(on).hasStatusOk().bodyJson().extractingPath("$.publishWhenReady").isEqualTo(true);
        assertThat(on).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");

        readyInService(item);
        refresh(item);
        refresh(item);                                           // segundo aviso idéntico: sin efecto
        var view = getMaterial(teacher, false);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("PUBLISHED");
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].publishWhenReady").isEqualTo(false);
        assertThat(events.stream(VideoStatusChanged.class).filter(e -> e.status().name().equals("READY")).count()).isEqualTo(1);
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);
    }

    @Test
    void aVideoThatBecomesReadyDoesNotPublishItsItemInAClosedCourse() {
        String s = section("Vídeos");
        String item = serviceVideoItem(s, "clase.mp4", 10);
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}")).hasStatusOk();
        String period = closeCourse();

        readyInService(item);
        refresh(item);

        assertThat(videoStatusOf(item)).as("el vídeo sí queda listo").isEqualTo("READY");
        assertThat(itemField(item, "status")).isEqualTo("DRAFT");
        assertThat(itemField(item, "publishWhenReady")).as("la marca sigue puesta").isEqualTo(true);
        assertThat(events.stream(ItemPublished.class).count()).isZero();

        // al reabrir, la docente lo publica a mano (la casilla con el vídeo ya listo publica en el acto)
        periodStatus(period, "ACTIVE");
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}"))
                .hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("PUBLISHED");
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);
    }

    @Test
    void publishWhenReadyRulesForReadyFailedAndOtherKinds() {
        String s = section("Vídeos");
        String ready = serviceVideoItem(s, "lista.mp4", 10);
        readyInService(ready);
        refresh(ready);
        assertThat(api.put(teacher, "/api/tenant/items/" + ready + "/publish-when-ready", "{\"enabled\":true}"))
                .hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("PUBLISHED");      // ya estaba listo: se publica ahora

        String failed = serviceVideoItem(s, "rota.mp4", 10);
        serviceReports(failed, "failed", null, null);
        refresh(failed);
        assertThat(api.put(teacher, "/api/tenant/items/" + failed + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(409);

        String link = link(s, "Enlace", "https://example.org");
        assertThat(api.put(teacher, "/api/tenant/items/" + link + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(422);
        assertThat(api.put(student, "/api/tenant/items/" + ready + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(403);
    }

    @Test
    void publishWhenReadyOnlyAppliesToDrafts() {
        String s = section("Vídeos");
        String published = serviceVideoItem(s, "publicada.mp4", 10);                                  // vídeo aún procesándose
        api.put(teacher, "/api/tenant/items/" + published + "/publication", "{\"status\":\"PUBLISHED\"}");
        assertThat(api.put(teacher, "/api/tenant/items/" + published + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(409);
        assertThat(itemField(published, "publishWhenReady")).isEqualTo(false);

        String scheduled = serviceVideoItem(s, "programada.mp4", 10);
        String at = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString();
        api.put(teacher, "/api/tenant/items/" + scheduled + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"" + at + "\"}");
        readyInService(scheduled);
        refresh(scheduled);                                                                     // listo: no debe saltarse la programación
        assertThat(api.put(teacher, "/api/tenant/items/" + scheduled + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(409);
        assertThat(itemField(scheduled, "status")).isEqualTo("SCHEDULED");
        assertThat(itemField(scheduled, "publishWhenReady")).isEqualTo(false);
        assertThat(events.stream(ItemPublished.class).count()).isEqualTo(1);                   // solo la publicación manual

        // desactivar se acepta siempre y limpia la marca (también una heredada en un ítem ya publicado)
        tenantSql(jdbc -> jdbc.update("UPDATE course_item SET publish_when_ready = true WHERE id = ?::uuid", published));
        var off = api.put(teacher, "/api/tenant/items/" + published + "/publish-when-ready", "{\"enabled\":false}");
        assertThat(off).hasStatusOk().bodyJson().extractingPath("$.publishWhenReady").isEqualTo(false);
        assertThat(off).bodyJson().extractingPath("$.status").isEqualTo("PUBLISHED");

        String draft = serviceVideoItem(s, "borrador.mp4", 10);
        api.put(teacher, "/api/tenant/items/" + draft + "/publish-when-ready", "{\"enabled\":true}");
        assertThat(api.put(teacher, "/api/tenant/items/" + draft + "/publish-when-ready", "{\"enabled\":false}"))
                .hasStatusOk().bodyJson().extractingPath("$.publishWhenReady").isEqualTo(false);
    }

    /** Si el evento llegara sin transacción (sin sincronización activa), la publicación se hace en el acto en una propia. */
    @Test
    void theListenerPublishesDirectlyWithoutAnActiveTransaction() {
        String s = section("Vídeos");
        String item = serviceVideoItem(s, "clase.mp4", 10);
        api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}");
        MaterialService target = AopTestUtils.getTargetObject(material);                        // sin el proxy transaccional
        UUID videoId = UUID.fromString(ownVideoIdOf(item));
        TenantContext.runAs(t.tenantId(), () -> target.onVideoStatusChanged(new VideoStatusChanged(videoId, VideoStatus.READY)));
        assertThat(itemField(item, "status")).isEqualTo("PUBLISHED");
    }

    @Test
    void aManualPublicationDecisionClearsPublishWhenReady() {
        String s = section("Vídeos");
        String item = serviceVideoItem(s, "clase.mp4", 10);
        api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}");
        var manual = api.put(teacher, "/api/tenant/items/" + item + "/publication", "{\"status\":\"DRAFT\"}");
        assertThat(manual).hasStatusOk().bodyJson().extractingPath("$.publishWhenReady").isEqualTo(false);

        readyInService(item);
        refresh(item);
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("DRAFT");
        assertThat(events.stream(ItemPublished.class).count()).isZero();
    }

    /**
     * R-C: el estado del vídeo se guarda (y su fila se libera) ANTES de esperar al curso. Con el listener dentro de la transacción
     * del vídeo, este quedaría sin READY mientras una edición del curso retiene su bloqueo (y con FOR UPDATE: interbloqueo).
     */
    @Test
    void theVideoStatusIsCommittedBeforeWaitingForTheCourseLock() throws Exception {
        String s = section("Vídeos");
        String item = serviceVideoItem(s, "clase.mp4", 10);
        api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}");
        readyInService(item);
        UUID videoId = UUID.fromString(ownVideoIdOf(item));

        CompletableFuture<Void> refresh;
        try (Connection editor = dataSource.getConnection()) {
            editor.setAutoCommit(false);
            try (PreparedStatement lock = editor.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                lock.setString(1, "material:" + courseId);             // lo que retiene una edición del curso en curso
                lock.execute();
            }
            refresh = CompletableFuture.runAsync(() -> TenantContext.runAs(t.tenantId(), () -> videos.refreshFromProvider(videoId)));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!"READY".equals(storedStatus(videoId)) && System.nanoTime() < deadline) Thread.sleep(20);
            assertThat(storedStatus(videoId)).isEqualTo("READY");      // confirmado mientras el curso sigue bloqueado
            assertThat(refresh).isNotDone();                           // la publicación espera al curso, fuera de esa transacción
            editor.commit();
        }
        refresh.get(10, TimeUnit.SECONDS);
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items[0].status").isEqualTo("PUBLISHED");
    }

    private Object itemField(String itemId, String field) {
        return ((java.util.List<?>) TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')]." + field)).get(0);
    }

    private String stored(String videoId, String column) {
        String[] value = new String[1];
        tenantSql(jdbc -> value[0] = jdbc.queryForObject("SELECT " + column + "::text FROM media_video WHERE id = ?::uuid", String.class, videoId));
        return value[0];
    }

    private String storedStatus(UUID videoId) {
        String[] status = new String[1];
        tenantSql(jdbc -> status[0] = jdbc.queryForObject("SELECT status FROM media_video WHERE id = ?", String.class, videoId));
        return status[0];
    }
}
