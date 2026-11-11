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
class VideoStatusFlowTest extends VideoFlowSupport {

    @Autowired Videos videos;
    @Autowired ApplicationEvents events;
    @Autowired MaterialService material;

    void refresh(String itemId) {
        UUID videoId = UUID.fromString(videoIdOf(itemId));
        TenantContext.runAs(t.tenantId(), () -> videos.refreshFromProvider(videoId));
    }

    @Test
    void refreshReadsTheApiAndMapsItsStatusCodes() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 1_000);
        bunny.setStatus(guidOf(item), 3, 0, 0);                  // API 3 = Transcoding
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");

        bunny.setStatus(guidOf(item), 4, 125, 9_000);            // API 4 = Finished
        refresh(item);
        var view = getMaterial(teacher, false);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].video.status").isEqualTo("READY");
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].video.durationSeconds").isEqualTo(125);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].video.thumbnailUrl")
                .isEqualTo("https://vz-test.b-cdn.net/" + guidOf(item) + "/thumbnail.jpg");

        String other = videoItem(s, "otra.mp4", 10);
        bunny.setStatus(guidOf(other), 6, 0, 0);                 // API 6 = UploadFailed
        refresh(other);
        assertThat(videoStatusOf(other)).isEqualTo("FAILED");
    }

    @Test
    void failedVideosReleaseTheirReservation() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 600);
        assertThat(videoBytesUsed()).isEqualTo(600);
        bunny.setStatus(guidOf(item), 5, 0, 0);                  // API 5 = Error
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
        assertThat(videoBytesUsed()).isZero();

        String ready = videoItem(s, "lista.mp4", 600);
        bunny.setStatus(guidOf(ready), 4, 60, 9_000);
        refresh(ready);
        assertThat(videoBytesUsed()).isEqualTo(9_000);           // tamaño real de Bunny, no el declarado
    }

    static final long MIB = 1024L * 1024;
    static final long GIB = 1024L * MIB;

    /** I-1: la firma TUS no fija el tamaño; quien declara 1 byte y sube 100 GiB queda en FAILED y el vídeo se borra en Bunny. */
    @Test
    void aVideoFarLargerThanDeclaredIsFailedAndQueuedForDeletion() {
        String s = section("Vídeos");
        String item = videoItem(s, "trampa.mp4", 1);
        String guid = guidOf(item);
        bunny.setStatus(guid, 3, 0, 100 * GIB);                  // aún codificando, pero Bunny ya informa el tamaño
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
        assertThat(stored(videoIdOf(item), "error")).isEqualTo("over-quota");
        assertThat(deletionQueued(guid)).isTrue();
        assertThat(videoBytesUsed()).isZero();                    // FAILED no cuenta

        String ready = videoItem(s, "lista.mp4", 1);
        bunny.setStatus(guidOf(ready), 4, 60, 100 * MIB + 4);    // 3 × 1 + 100 MiB + 1: justo por encima del margen
        refresh(ready);
        assertThat(videoStatusOf(ready)).isEqualTo("FAILED");
        assertThat(deletionQueued(guidOf(ready))).isTrue();
    }

    /** I-1: también por encima de 3 × el máximo por vídeo efectivo (aquí el de la institución), aunque lo declarado fuera grande. */
    @Test
    void aVideoOverThreeTimesTheEffectiveMaximumIsFailed() {
        setVideoQuota(50 * GIB, 10 * MIB);
        String s = section("Vídeos");
        String item = videoItem(s, "grande.mp4", 10 * MIB);
        bunny.setStatus(guidOf(item), 4, 60, 30 * MIB + 1);      // < 3 × 10 MiB + 100 MiB, pero > 3 × 10 MiB
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
        assertThat(stored(videoIdOf(item), "error")).isEqualTo("over-quota");
        assertThat(deletionQueued(guidOf(item))).isTrue();
    }

    /**
     * ADR-0028: el máximo por vídeo de fábrica baja de 5 GiB a 1 GiB (S3). El corte anti-coste de Bunny no puede bajar con él: un vídeo creado
     * cuando el máximo era 5 GiB y que sigue codificándose al desplegar no debe borrarse (declarado 4 GiB, Bunny informa 8 GiB ≈ 2 ×).
     */
    @Test
    void theAntiCostCutDoesNotShrinkWithTheLowerFactoryDefault() {
        setVideoQuota(50 * GIB, 5 * GIB);                          // como estaba antes de V13
        String s = section("Vídeos");
        String item = videoItem(s, "larga.mp4", 4 * GIB);
        setVideoQuota(null, null);                                 // ahora rige el valor de fábrica nuevo (1 GiB)
        bunny.setStatus(guidOf(item), 3, 30, 8 * GIB);
        refresh(item);
        assertThat(videoStatusOf(item)).isNotEqualTo("FAILED");
        assertThat(deletionQueued(guidOf(item))).isFalse();
    }

    /** I-1: el tamaño de Bunny suma todas las resoluciones (≈ 2 × el original): eso no es abuso. */
    @Test
    void aLegitimateVideoWithAllItsResolutionsStaysReady() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", GIB);
        bunny.setStatus(guidOf(item), 3, 0, GIB);
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");
        bunny.setStatus(guidOf(item), 4, 3_600, 2 * GIB);
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(deletionQueued(guidOf(item))).isFalse();
        assertThat(videoBytesUsed()).isEqualTo(2 * GIB);
    }

    @Test
    void aVideoDeletedInBunnyBecomesFailed() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        bunny.reset();                                           // Bunny ya no lo conoce
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
        assertThat(stored(videoIdOf(item), "error")).isEqualTo("bunny-not-found");
    }

    @Test
    void anUnknownApiCodeChangesNothing() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        bunny.setStatus(guidOf(item), 99, 30, 500);
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("CREATED");
        assertThat(stored(videoIdOf(item), "error")).isNull();
        assertThat(events.stream(VideoStatusChanged.class).count()).isZero();
    }

    @Test
    void anUnsafeThumbnailFileNameIsNotTurnedIntoAUrl() {
        String s = section("Vídeos");
        for (String unsafe : new String[] {"../x", "a/b"}) {
            String item = videoItem(s, "clase.mp4", 10);
            bunny.setThumbnailFileName(guidOf(item), unsafe);
            bunny.setStatus(guidOf(item), 4, 30, 500);
            refresh(item);
            assertThat(videoStatusOf(item)).isEqualTo("READY");
            assertThat(stored(videoIdOf(item), "thumbnail_url")).as(unsafe).isNull();
        }
    }

    @Test
    void aReadyVideoIsNeverDowngraded() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        bunny.setStatus(guidOf(item), 4, 30, 500);
        refresh(item);
        String readyAt = stored(videoIdOf(item), "updated_at");
        bunny.setStatus(guidOf(item), 3, 0, 0);                  // re-codificación (o aviso tardío): sigue listo
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(stored(videoIdOf(item), "updated_at")).isEqualTo(readyAt);   // ni siquiera se toca
        bunny.setStatus(guidOf(item), 5, 0, 0);
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        bunny.reset();                                           // 404 (p. ej. otra biblioteca configurada): sigue listo
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(videoBytesUsed()).isEqualTo(500);
        assertThat(events.stream(VideoStatusChanged.class).count()).isEqualTo(1);
    }

    @Test
    void publishWhenReadyPublishesTheItemOnceTheVideoIsReady() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        var on = api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}");
        assertThat(on).hasStatusOk().bodyJson().extractingPath("$.publishWhenReady").isEqualTo(true);
        assertThat(on).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");

        bunny.setStatus(guidOf(item), 4, 30, 500);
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
        String item = videoItem(s, "clase.mp4", 10);
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}")).hasStatusOk();
        String period = closeCourse();

        bunny.setStatus(guidOf(item), 4, 30, 500);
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
        String ready = videoItem(s, "lista.mp4", 10);
        bunny.setStatus(guidOf(ready), 4, 30, 500);
        refresh(ready);
        assertThat(api.put(teacher, "/api/tenant/items/" + ready + "/publish-when-ready", "{\"enabled\":true}"))
                .hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("PUBLISHED");      // ya estaba listo: se publica ahora

        String failed = videoItem(s, "rota.mp4", 10);
        bunny.setStatus(guidOf(failed), 5, 0, 0);
        refresh(failed);
        assertThat(api.put(teacher, "/api/tenant/items/" + failed + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(409);

        String link = link(s, "Enlace", "https://example.org");
        assertThat(api.put(teacher, "/api/tenant/items/" + link + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(422);
        assertThat(api.put(student, "/api/tenant/items/" + ready + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(403);
    }

    @Test
    void publishWhenReadyOnlyAppliesToDrafts() {
        String s = section("Vídeos");
        String published = videoItem(s, "publicada.mp4", 10);                                  // vídeo aún procesándose
        api.put(teacher, "/api/tenant/items/" + published + "/publication", "{\"status\":\"PUBLISHED\"}");
        assertThat(api.put(teacher, "/api/tenant/items/" + published + "/publish-when-ready", "{\"enabled\":true}")).hasStatus(409);
        assertThat(itemField(published, "publishWhenReady")).isEqualTo(false);

        String scheduled = videoItem(s, "programada.mp4", 10);
        String at = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString();
        api.put(teacher, "/api/tenant/items/" + scheduled + "/publication", "{\"status\":\"SCHEDULED\",\"publishAt\":\"" + at + "\"}");
        bunny.setStatus(guidOf(scheduled), 4, 30, 500);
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

        String draft = videoItem(s, "borrador.mp4", 10);
        api.put(teacher, "/api/tenant/items/" + draft + "/publish-when-ready", "{\"enabled\":true}");
        assertThat(api.put(teacher, "/api/tenant/items/" + draft + "/publish-when-ready", "{\"enabled\":false}"))
                .hasStatusOk().bodyJson().extractingPath("$.publishWhenReady").isEqualTo(false);
    }

    /** Si el evento llegara sin transacción (sin sincronización activa), la publicación se hace en el acto en una propia. */
    @Test
    void theListenerPublishesDirectlyWithoutAnActiveTransaction() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}");
        MaterialService target = AopTestUtils.getTargetObject(material);                        // sin el proxy transaccional
        UUID videoId = UUID.fromString(videoIdOf(item));
        TenantContext.runAs(t.tenantId(), () -> target.onVideoStatusChanged(new VideoStatusChanged(videoId, VideoStatus.READY)));
        assertThat(itemField(item, "status")).isEqualTo("PUBLISHED");
    }

    @Test
    void aManualPublicationDecisionClearsPublishWhenReady() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}");
        var manual = api.put(teacher, "/api/tenant/items/" + item + "/publication", "{\"status\":\"DRAFT\"}");
        assertThat(manual).hasStatusOk().bodyJson().extractingPath("$.publishWhenReady").isEqualTo(false);

        bunny.setStatus(guidOf(item), 4, 30, 500);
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
        String item = videoItem(s, "clase.mp4", 10);
        api.put(teacher, "/api/tenant/items/" + item + "/publish-when-ready", "{\"enabled\":true}");
        bunny.setStatus(guidOf(item), 4, 30, 500);
        UUID videoId = UUID.fromString(videoIdOf(item));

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
