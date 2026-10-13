package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.RemoteVideo;
import cloud.aulasvirtuales.lms.media.TusUpload;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class MediaBunnyServiceTest extends AbstractIntegrationTest {

    @Autowired Videos videos;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    final FakeBunny bunny = FakeBunny.get();
    TestFixtures.ProvisionedTenant t;
    UUID rootId;

    @BeforeEach
    void seed() {
        bunny.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        BunnyTestSettings.configure(settings, rootId);
        t = fixtures.provision("mbs");
    }

    @AfterEach
    void clear() { BunnyTestSettings.clear(settings, rootId); }

    <T> T as(TestFixtures.ProvisionedTenant tenant, Supplier<T> action) { return TenantContext.runAs(tenant.tenantId(), action); }

    static ErrorCode code(Throwable e) { return ((DomainException) e).code(); }

    /** Implementación independiente de la del servicio (MessageDigest directo). */
    static String sha256(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    boolean queued(String guid) {
        return new JdbcTemplate(dataSource).queryForObject("SELECT count(*) FROM media_remote_deletion WHERE external_id = ?", Integer.class, guid) == 1;
    }

    @Test
    void withoutBunnyNothingIsCreated() {
        BunnyTestSettings.clear(settings, rootId);
        assertThat(as(t, () -> videos.bunnyConfigured())).isFalse();
        assertThatThrownBy(() -> as(t, () -> videos.createRemote("Clase"))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.MEDIA_NOT_CONFIGURED));
        assertThat(bunny.videoCount()).isZero();
    }

    @Test
    void eachInstitutionGetsOneCollectionThatIsReused() {
        RemoteVideo a1 = as(t, () -> videos.createRemote("A1"));
        RemoteVideo a2 = as(t, () -> videos.createRemote("A2"));
        TestFixtures.ProvisionedTenant other = fixtures.provision("mbs2");
        RemoteVideo b = as(other, () -> videos.createRemote("B"));
        assertThat(a1.libraryId()).isEqualTo(FakeBunny.LIBRARY_ID);
        assertThat(a2.collectionId()).isEqualTo(a1.collectionId());
        assertThat(b.collectionId()).isNotEqualTo(a1.collectionId());
        assertThat(bunny.collectionCount()).isEqualTo(2);
        assertThat(bunny.video(a1.guid())).hasValueSatisfying(v -> assertThat(v.collectionId()).isEqualTo(a1.collectionId()));
    }

    @Test
    void registeredUploadsAreSignedFor24HoursAndReserveQuota() throws Exception {
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView v = as(t, () -> videos.registerBunny(r, "Clase", 700, t.adminUserId()));
        assertThat(v.provider()).isEqualTo(MediaProvider.BUNNY);
        assertThat(v.status()).isEqualTo(VideoStatus.CREATED);
        assertThat(v.externalId()).isEqualTo(r.guid());
        assertThat(v.embedUrl()).isNull();

        TusUpload up = as(t, () -> videos.signUpload(v.id()));
        long now = Instant.now().getEpochSecond();
        assertThat(up.expire()).isBetween(now + 86_400 - 60, now + 86_400 + 60);
        assertThat(up.videoId()).isEqualTo(r.guid());
        assertThat(up.libraryId()).isEqualTo(FakeBunny.LIBRARY_ID);
        assertThat(up.endpoint()).isEqualTo("https://video.bunnycdn.com/tusupload");
        assertThat(up.collectionId()).isEqualTo(r.collectionId());
        assertThat(up.signature()).isEqualTo(sha256(FakeBunny.LIBRARY_ID + FakeBunny.API_KEY + up.expire() + r.guid()));

        assertThat(as(t, () -> videos.videoBytesInUse())).isEqualTo(700L);
        assertThat(as(fixtures.provision("mbs3"), () -> videos.videoBytesInUse())).isZero();
    }

    @Test
    void providerFailuresAre502AndDiscardedVideosAreQueued() {
        bunny.failWith("POST", "/videos", 500);
        assertThatThrownBy(() -> as(t, () -> videos.createRemote("Clase"))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.MEDIA_PROVIDER_ERROR));
        bunny.clearFailures();
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        as(t, () -> { videos.discardRemote(r); return null; });
        assertThat(queued(r.guid())).isTrue();
    }

    @Test
    void deletingABunnyVideoQueuesItsRemoteDeletionAndFreesTheQuota() {
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView v = as(t, () -> videos.registerBunny(r, "Clase", 500, t.adminUserId()));
        as(t, () -> { videos.delete(v.id()); return null; });
        assertThat(as(t, () -> videos.find(v.id()))).isEmpty();
        assertThat(queued(r.guid())).isTrue();
        assertThat(as(t, () -> videos.videoBytesInUse())).isZero();
    }

    @Test
    void changingTheLibraryCreatesAnotherCollectionForTheInstitution() {
        RemoteVideo before = as(t, () -> videos.createRemote("A"));
        // La colección guardada pertenece a otra biblioteca (la de antes del cambio): no se reutiliza.
        tenantSql(t, jdbc -> assertThat(jdbc.update("UPDATE media_collection SET library_id = '99999' WHERE tenant_id = ?", t.tenantId())).isEqualTo(1));
        RemoteVideo after = as(t, () -> videos.createRemote("B"));
        assertThat(after.collectionId()).isNotEqualTo(before.collectionId());
        assertThat(bunny.collectionCount()).isEqualTo(2);
        assertThat(bunny.video(after.guid())).hasValueSatisfying(v -> assertThat(v.collectionId()).isEqualTo(after.collectionId()));
        assertThat(as(t, () -> videos.createRemote("C")).collectionId()).isEqualTo(after.collectionId());
    }

    @Test
    void videoBytesInUseCountRealSizeOfReadyVideosDeclaredSizeOtherwiseAndNeverFailedOnes() {
        VideoView ready = as(t, () -> videos.registerBunny(as(t, () -> videos.createRemote("R")), "R", 100, t.adminUserId()));
        VideoView unsized = as(t, () -> videos.registerBunny(as(t, () -> videos.createRemote("U")), "U", 200, t.adminUserId()));
        VideoView failed = as(t, () -> videos.registerBunny(as(t, () -> videos.createRemote("F")), "F", 400, t.adminUserId()));
        VideoView pending = as(t, () -> videos.registerBunny(as(t, () -> videos.createRemote("P")), "P", 800, t.adminUserId()));
        tenantSql(t, jdbc -> {
            jdbc.update("UPDATE media_video SET status = 'READY', size_bytes = 1000 WHERE id = ?", ready.id());
            jdbc.update("UPDATE media_video SET status = 'READY', size_bytes = 0 WHERE id = ?", unsized.id());
            jdbc.update("UPDATE media_video SET status = 'FAILED' WHERE id = ?", failed.id());
        });
        assertThat(pending.status()).isEqualTo(VideoStatus.CREATED);
        assertThat(as(t, () -> videos.videoBytesInUse())).isEqualTo(1000L + 200L + 800L);
    }

    void tenantSql(TestFixtures.ProvisionedTenant tenant, Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.tenantId().toString());
            work.accept(jdbc);
        });
    }

    void setStatus(TestFixtures.ProvisionedTenant tenant, UUID videoId, String status) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenant.tenantId().toString());
            assertThat(jdbc.update("UPDATE media_video SET status = ? WHERE id = ?", status, videoId)).isEqualTo(1);
        });
    }

    @Test
    void concurrentFirstUploadsCreateASingleCollection() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<RemoteVideo>> jobs = List.of(1, 2, 3, 4).stream()
                    .<Callable<RemoteVideo>>map(i -> () -> as(t, () -> videos.createRemote("V" + i))).toList();
            List<String> collections = pool.invokeAll(jobs, 30, TimeUnit.SECONDS).stream().map(f -> get(f).collectionId()).distinct().toList();
            assertThat(collections).hasSize(1);
            assertThat(bunny.collectionCount()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    static RemoteVideo get(Future<RemoteVideo> f) {
        try { return f.get(); } catch (Exception e) { throw new AssertionError(e); }
    }

    @Test
    void signingOnlyWorksForPendingBunnyVideosOfTheInstitution() {
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView v = as(t, () -> videos.registerBunny(r, "Clase", 10, t.adminUserId()));
        VideoView yt = as(t, () -> videos.createYouTube(videos.parseYouTube("https://youtu.be/dQw4w9WgXcQ"), "yt", t.adminUserId()));
        assertThatThrownBy(() -> as(t, () -> videos.signUpload(yt.id()))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));
        TestFixtures.ProvisionedTenant other = fixtures.provision("mbs4");
        assertThatThrownBy(() -> as(other, () -> videos.signUpload(v.id()))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));
        setStatus(t, v.id(), "UPLOADING");
        assertThat(as(t, () -> videos.signUpload(v.id())).videoId()).isEqualTo(r.guid());
        setStatus(t, v.id(), "READY");
        assertThatThrownBy(() -> as(t, () -> videos.signUpload(v.id()))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.CONFLICT));
    }

    /**
     * Un external_id que no es un GUID canónico (p. ej. el de una fila restaurada de un respaldo) nunca se firma: la firma concatena
     * caducidad y vídeo sin separador, así que "0" + GUID ajeno valdría para ese GUID con una caducidad diez veces mayor.
     */
    @Test
    void aBunnyRowWhoseExternalIdIsNotACanonicalGuidIsNeverSigned() {
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView v = as(t, () -> videos.registerBunny(r, "Clase", 10, t.adminUserId()));
        String guid = r.guid();
        for (String forged : List.of("0" + guid, guid + "0", guid + "\n", guid.replace("-", ""), "A" + guid.substring(1))) {
            tenantSql(t, jdbc -> assertThat(jdbc.update("UPDATE media_video SET external_id = ? WHERE id = ?", forged, v.id())).isEqualTo(1));
            assertThatThrownBy(() -> as(t, () -> videos.signUpload(v.id()))).as(forged)
                    .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));
        }
        tenantSql(t, jdbc -> assertThat(jdbc.update("UPDATE media_video SET external_id = ? WHERE id = ?", guid, v.id())).isEqualTo(1));
        assertThat(as(t, () -> videos.signUpload(v.id())).videoId()).isEqualTo(guid);
    }

    void setExternalId(UUID videoId, String externalId) {
        tenantSql(t, jdbc -> assertThat(jdbc.update("UPDATE media_video SET external_id = ? WHERE id = ?", externalId, videoId)).isEqualTo(1));
    }

    int queuedDeletions() { return new JdbcTemplate(dataSource).queryForObject("SELECT count(*) FROM media_remote_deletion", Integer.class); }

    /** F9: variantes del GUID de otro vídeo de la biblioteca compartida (sufijo, mayúsculas, sin guiones). */
    static List<String> forgeries(String guid) { return List.of(guid + "1", guid.toUpperCase(), guid.replace("-", "")); }

    /** El token concatena clave, vídeo y caducidad sin separador: GUID ajeno + "1" valdría para ese GUID con otra caducidad. */
    @Test
    void aBunnyRowWhoseExternalIdIsNotACanonicalGuidIsNeverPlayed() throws Exception {
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView v = as(t, () -> videos.registerBunny(r, "Clase", 10, t.adminUserId()));
        setStatus(t, v.id(), "READY");
        String guid = r.guid();
        for (String forged : forgeries(guid)) {
            setExternalId(v.id(), forged);
            assertThatThrownBy(() -> as(t, () -> videos.playbackUrl(v.id()))).as(forged)
                    .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.NOT_FOUND));
        }
        setExternalId(v.id(), guid);
        var url = as(t, () -> videos.playbackUrl(v.id()));
        long expires = url.expiresAt().getEpochSecond();
        assertThat(url.embedUrl()).endsWith("/" + FakeBunny.LIBRARY_ID + "/" + guid + "?token=" + sha256(FakeBunny.TOKEN_KEY + guid + expires) + "&expires=" + expires);
    }

    /** Una variante en mayúsculas pasa el índice único y el patrón del cliente HTTP: borraría el vídeo de otra institución. */
    @Test
    void aBunnyRowWhoseExternalIdIsNotACanonicalGuidNeverQueuesARemoteDeletion() {
        String victim = as(fixtures.provision("mbs5"), () -> videos.createRemote("Ajeno")).guid();
        int base = queuedDeletions();                                // la cola es de plataforma: otras pruebas dejan filas
        for (String forged : forgeries(victim)) {
            VideoView v = as(t, () -> videos.registerBunny(as(t, () -> videos.createRemote("Clase")), "Clase", 10, t.adminUserId()));
            VideoView abandoned = as(t, () -> videos.registerBunny(as(t, () -> videos.createRemote("Clase")), "Clase", 10, t.adminUserId()));
            setExternalId(v.id(), forged);
            setExternalId(abandoned.id(), forged + "0");
            as(t, () -> { videos.delete(v.id()); return null; });
            assertThat(as(t, () -> videos.deleteAbandoned(abandoned.id()))).as(forged).isTrue();
            assertThat(as(t, () -> videos.find(v.id()))).as(forged).isEmpty();          // la fila local sí se borra
            assertThat(as(t, () -> videos.find(abandoned.id()))).as(forged).isEmpty();
            assertThat(queuedDeletions()).as(forged).isEqualTo(base);
        }
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView own = as(t, () -> videos.registerBunny(r, "Clase", 10, t.adminUserId()));
        assertThat(as(t, () -> videos.deleteAbandoned(own.id()))).isTrue();
        assertThat(queued(r.guid())).isTrue();
        assertThat(queuedDeletions()).isEqualTo(base + 1);
    }

    /** Sin llamar a Bunny: la fila queda FAILED (bunny-not-found) como ante un 404, y así la limpieza la retira. */
    @Test
    void aBunnyRowWhoseExternalIdIsNotACanonicalGuidIsNeverReadFromBunny() {
        RemoteVideo victim = as(fixtures.provision("mbs6"), () -> videos.createRemote("Ajeno"));
        bunny.setStatus(victim.guid(), 4, 60, 1_000_000_000L);       // de leerse, sería READY y muy por encima de lo declarado
        int base = queuedDeletions();
        for (String forged : forgeries(victim.guid())) {
            VideoView v = as(t, () -> videos.registerBunny(as(t, () -> videos.createRemote("Clase")), "Clase", 10, t.adminUserId()));
            setExternalId(v.id(), forged);
            long before = bunny.count("GET", "/videos");
            assertThat(as(t, () -> videos.refreshFromProvider(v.id()))).as(forged)
                    .hasValueSatisfying(x -> assertThat(x.status()).isEqualTo(VideoStatus.FAILED));
            assertThat(as(t, () -> videos.confirmAbandoned(List.of(v.id())))).as(forged).containsExactly(v.id());
            assertThat(bunny.count("GET", "/videos")).as(forged).isEqualTo(before);
            tenantSql(t, jdbc -> assertThat(jdbc.queryForObject("SELECT error FROM media_video WHERE id = ?", String.class, v.id()))
                    .isEqualTo(MediaService.NOT_FOUND_ERROR));
        }
        assertThat(queuedDeletions()).isEqualTo(base);
        assertThat(bunny.video(victim.guid())).isPresent();

        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView own = as(t, () -> videos.registerBunny(r, "Clase", 10, t.adminUserId()));
        bunny.setStatus(r.guid(), 4, 60, 500);
        long before = bunny.count("GET", "/videos");
        assertThat(as(t, () -> videos.refreshFromProvider(own.id()))).hasValueSatisfying(x -> assertThat(x.status()).isEqualTo(VideoStatus.READY));
        assertThat(bunny.count("GET", "/videos")).isEqualTo(before + 1);
    }

    @Test
    void deletingWithoutBunnyConfiguredStillDeletesTheRecord() {
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        VideoView v = as(t, () -> videos.registerBunny(r, "Clase", 5, t.adminUserId()));
        BunnyTestSettings.clear(settings, rootId);
        as(t, () -> { videos.delete(v.id()); return null; });
        assertThat(as(t, () -> videos.find(v.id()))).isEmpty();
        // M-4: sin biblioteca configurada se encola en la de la colección de la institución (antes no se encolaba)
        assertThat(new JdbcTemplate(dataSource).queryForList("SELECT library_id FROM media_remote_deletion WHERE external_id = ?", String.class, r.guid()))
                .containsExactly(FakeBunny.LIBRARY_ID);
    }

    @Test
    void enqueueingTheSameRemoteVideoTwiceIsIdempotent() {
        RemoteVideo r = as(t, () -> videos.createRemote("Clase"));
        as(t, () -> { videos.discardRemote(r); videos.discardRemote(r); return null; });
        assertThat(queued(r.guid())).isTrue();
    }
}
