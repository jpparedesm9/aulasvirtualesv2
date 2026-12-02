package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.AnalysisRequested;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** {@code Videos.requestAnalysis} (pedir el análisis de un vídeo ya subido) contra FakeVideoService: éxito, repetición, reanálisis y tabla de errores. */
class VideoAnalysisRequestTest extends AbstractIntegrationTest {

    @Autowired Videos videos;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    final FakeVideoService fake = FakeVideoService.get();
    final List<UUID> tenants = new ArrayList<>();
    UUID rootId;
    UUID tenant;

    @BeforeEach
    void setUp() {
        fake.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        tenant = fixtures.provision("var").tenantId();
        tenants.add(tenant);
    }

    @AfterEach
    void tearDown() {
        for (UUID id : tenants) sql(id, jdbc -> jdbc.update("DELETE FROM media_video WHERE tenant_id = ?", id));
        tenants.clear();
        VideoServiceTestSettings.clear(settings, rootId);
    }

    <T> T sql(UUID id, java.util.function.Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, id.toString());
            return work.apply(jdbc);
        });
    }

    record Seeded(UUID id, String external) { }

    /** Vídeo del servicio en la BD (y en el fake, sin análisis) con el estado local dado. */
    Seeded seed(String status) {
        UUID id = UUID.randomUUID();
        String external = fake.register(id.toString(), tenant.toString());
        sql(tenant, jdbc -> jdbc.update("""
                INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, encode_progress, declared_size_bytes)
                VALUES (?, ?, 'VIDEO_SERVICE', ?, 'Clase', ?, 100, 1000)""", id, tenant, external, status));
        return new Seeded(id, external);
    }

    Map<String, Object> row(UUID id) {
        return sql(tenant, jdbc -> jdbc.queryForMap(
                "SELECT status, analysis_status, analysis_arev, analysis_error, analysis_ingest_failures FROM media_video WHERE id = ?", id));
    }

    java.sql.Timestamp updatedAt(UUID id) {
        return sql(tenant, jdbc -> jdbc.queryForObject("SELECT updated_at FROM media_video WHERE id = ?", java.sql.Timestamp.class, id));
    }

    AnalysisRequested request(UUID id, boolean reanalyze) { return TenantContext.runAs(tenant, () -> videos.requestAnalysis(id, reanalyze)); }

    ErrorCode errorOf(UUID id, boolean reanalyze) {
        DomainException e = org.junit.jupiter.api.Assertions.assertThrows(DomainException.class, () -> request(id, reanalyze));
        return e.code();
    }

    long audits(String action) {
        return new JdbcTemplate(dataSource).queryForObject("SELECT count(*) FROM platform_audit WHERE action = ?", Long.class, action);
    }

    @Test
    void newAnalysisIsQueuedAndStored() {
        Seeded s = seed("READY");
        sql(tenant, jdbc -> jdbc.update("UPDATE media_video SET analysis_error = 'INGEST_FAILED', analysis_ingest_failures = 3 WHERE id = ?", s.id()));
        long before = audits("videoservice.analysis.requested");

        AnalysisRequested r = request(s.id(), false);

        assertThat(r).isEqualTo(new AnalysisRequested(1, "queued"));
        Map<String, Object> row = row(s.id());
        assertThat(row).containsEntry("analysis_status", "queued").containsEntry("analysis_arev", 1).containsEntry("analysis_error", null)
                .containsEntry("analysis_ingest_failures", 0).containsEntry("status", "READY");
        assertThat(fake.count("POST", "/v1/videos/" + s.external() + "/analysis")).isEqualTo(1);
        assertThat(fake.requests().getLast().body()).doesNotContain("reanalyze");
        assertThat(audits("videoservice.analysis.requested")).isEqualTo(before + 1);
        String detail = new JdbcTemplate(dataSource).queryForObject(
                "SELECT detail FROM platform_audit WHERE action = 'videoservice.analysis.requested' ORDER BY at DESC LIMIT 1", String.class);
        assertThat(detail).isEqualTo("arev=1");
    }

    @Test
    void anUnknownAcceptedStatusIsStoredAsQueued() {
        for (String odd : new String[] {"pending", "", null}) {
            fake.reset();
            Seeded s = seed("READY");
            fake.acceptAnalysisWithStatus(odd);

            AnalysisRequested r = request(s.id(), false);   // sin 500 por el CHECK de analysis_status

            assertThat(r).isEqualTo(new AnalysisRequested(1, "queued"));
            assertThat(row(s.id())).containsEntry("analysis_status", "queued").containsEntry("analysis_arev", 1);
        }
    }

    @Test
    void repeatedRequestWhileQueuedKeepsTheSameArev() {
        Seeded s = seed("READY");
        assertThat(request(s.id(), false).arev()).isEqualTo(1);
        java.sql.Timestamp updatedAt = updatedAt(s.id());

        assertThat(request(s.id(), false)).isEqualTo(new AnalysisRequested(1, "queued"));

        assertThat(row(s.id())).containsEntry("analysis_status", "queued").containsEntry("analysis_arev", 1);
        assertThat(updatedAt(s.id())).isEqualTo(updatedAt);
    }

    @Test
    void reanalyzeCreatesTheNextArev() {
        Seeded s = seed("READY");
        fake.setAnalysis(s.external(), "ready", 1);
        sql(tenant, jdbc -> jdbc.update("UPDATE media_video SET analysis_status = 'ready', analysis_arev = 1 WHERE id = ?", s.id()));

        AnalysisRequested r = request(s.id(), true);

        assertThat(r).isEqualTo(new AnalysisRequested(2, "queued"));
        assertThat(row(s.id())).containsEntry("analysis_status", "queued").containsEntry("analysis_arev", 2);
        assertThat(fake.requests().getLast().body()).contains("\"reanalyze\":true").contains("\"regenerateAssets\":false");
        String detail = new JdbcTemplate(dataSource).queryForObject(
                "SELECT detail FROM platform_audit WHERE action = 'videoservice.analysis.requested' ORDER BY at DESC LIMIT 1", String.class);
        assertThat(detail).isEqualTo("arev=2 reanalyze");
    }

    @Test
    void existingReadyAnalysisWithoutReanalyzeIsAConflictAndChangesNothing() {
        Seeded s = seed("READY");
        fake.setAnalysis(s.external(), "ready", 1);
        sql(tenant, jdbc -> jdbc.update("UPDATE media_video SET analysis_status = 'ready', analysis_arev = 1 WHERE id = ?", s.id()));

        assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.VIDEO_ANALYSIS_EXISTS);
        assertThat(row(s.id())).containsEntry("analysis_status", "ready").containsEntry("analysis_arev", 1);
    }

    @Test
    void analysisSwitchedOffMapsToNotEnabledLeavesTheRowAloneAndAudits() {
        for (int[] st : new int[][] {{403}, {501}}) {
            fake.reset();
            Seeded s = seed("READY");
            fake.rejectAnalysisRequest(st[0], st[0] == 403 ? "ANALYSIS_NOT_ENABLED" : "ANALYSIS_DISABLED");
            resetUnavailableAuditThrottle();   // como mucho una vez por hora: aquí se levanta para probar que requestAnalysis audita
            long before = audits("videoservice.analysis.unavailable");

            assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.VIDEO_ANALYSIS_NOT_ENABLED);

            assertThat(row(s.id())).containsEntry("analysis_status", "none").containsEntry("analysis_arev", null);
            assertThat(audits("videoservice.analysis.unavailable")).isEqualTo(before + 1);
            String detail = new JdbcTemplate(dataSource).queryForObject(
                    "SELECT detail FROM platform_audit WHERE action = 'videoservice.analysis.unavailable' ORDER BY at DESC LIMIT 1", String.class);
            assertThat(detail).startsWith("status=" + st[0]);
        }
    }

    @SuppressWarnings("unchecked")
    void resetUnavailableAuditThrottle() {
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(videos);
        ((java.util.concurrent.atomic.AtomicReference<java.time.Instant>) org.springframework.test.util.ReflectionTestUtils.getField(target, "lastAnalysisAudit"))
                .set(java.time.Instant.MIN);
    }

    @Test
    void remoteNotReadyMapsToVideoNotReady() {
        Seeded s = seed("READY");
        fake.rejectAnalysisRequest(409, "VIDEO_NOT_READY");
        assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.VIDEO_NOT_READY);
        assertThat(row(s.id())).containsEntry("analysis_status", "none");
    }

    @Test
    void budgetExceededMapsToItsOwnError() {
        Seeded s = seed("READY");
        fake.rejectAnalysisRequest(429, "BUDGET_EXCEEDED");
        assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.VIDEO_ANALYSIS_BUDGET_EXCEEDED);
        assertThat(row(s.id())).containsEntry("analysis_status", "none");
    }

    @Test
    void suspendedOrDisabledServiceIsReportedAsSuch() {
        Seeded s = seed("READY");
        fake.rejectAnalysisRequest(402, "TENANT_SUSPENDED");
        assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.VIDEO_SERVICE_SUSPENDED);
        fake.rejectAnalysisRequest(403, "SERVICE_DISABLED");
        assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.VIDEO_SERVICE_DISABLED);
        assertThat(row(s.id())).containsEntry("analysis_status", "none");
    }

    @Test
    void everythingElseIsAProviderError() {
        Seeded s = seed("READY");
        for (int[] st : new int[][] {{429}, {404}, {500}, {503}}) {
            fake.rejectAnalysisRequest(st[0], st[0] == 429 ? "RATE_LIMITED" : st[0] == 404 ? "NOT_FOUND" : "INTERNAL");
            assertThat(errorOf(s.id(), false)).as("status %s", st[0]).isEqualTo(ErrorCode.MEDIA_PROVIDER_ERROR);
        }
        assertThat(row(s.id())).containsEntry("analysis_status", "none");
    }

    @Test
    void processingVideoIsNotReadyAndTheServiceIsNotCalled() {
        Seeded s = seed("PROCESSING");
        assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.VIDEO_NOT_READY);
        assertThat(fake.count("POST", "/v1/videos/*")).isZero();
    }

    @Test
    void otherProvidersAreNotReadyAndTheServiceIsNotCalled() {
        UUID bunny = UUID.randomUUID();
        UUID youtube = UUID.randomUUID();
        sql(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, encode_progress, declared_size_bytes)
                    VALUES (?, ?, 'BUNNY', ?, 'Clase', 'READY', 100, 1000)""", bunny, tenant, "guid-" + bunny);
            jdbc.update("""
                    INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, encode_progress, declared_size_bytes)
                    VALUES (?, ?, 'YOUTUBE', 'dQw4w9WgXcQ', 'Clase', 'READY', 100, 0)""", youtube, tenant);
            return null;
        });
        assertThat(errorOf(bunny, false)).isEqualTo(ErrorCode.VIDEO_NOT_READY);
        assertThat(errorOf(youtube, true)).isEqualTo(ErrorCode.VIDEO_NOT_READY);
        assertThat(fake.requests()).isEmpty();
    }

    @Test
    void unknownVideoIsNotReady() {
        assertThat(errorOf(UUID.randomUUID(), false)).isEqualTo(ErrorCode.VIDEO_NOT_READY);
    }

    @Test
    void notConfiguredIsMediaNotConfigured() {
        Seeded s = seed("READY");
        VideoServiceTestSettings.clear(settings, rootId);
        assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.MEDIA_NOT_CONFIGURED);
        assertThat(fake.requests()).isEmpty();
    }
}
