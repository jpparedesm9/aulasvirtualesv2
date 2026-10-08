package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class VideoStatusFlowTest extends VideoFlowSupport {

    @Autowired Videos videos;
    @Autowired ApplicationEvents events;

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

    @Test
    void aVideoDeletedInBunnyBecomesFailed() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        bunny.reset();                                           // Bunny ya no lo conoce
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("FAILED");
    }

    @Test
    void aReadyVideoIsNeverDowngraded() {
        String s = section("Vídeos");
        String item = videoItem(s, "clase.mp4", 10);
        bunny.setStatus(guidOf(item), 4, 30, 500);
        refresh(item);
        bunny.setStatus(guidOf(item), 3, 0, 0);                  // re-codificación (o aviso tardío): sigue listo
        refresh(item);
        assertThat(videoStatusOf(item)).isEqualTo("READY");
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

    private String storedStatus(UUID videoId) {
        String[] status = new String[1];
        tenantSql(jdbc -> status[0] = jdbc.queryForObject("SELECT status FROM media_video WHERE id = ?", String.class, videoId));
        return status[0];
    }
}
