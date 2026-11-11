package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Limpieza programada del foro: reportes resueltos antiguos y adjuntos huérfanos, institución por institución. */
@Import(ForumRetentionTest.MemoryStorage.class)
class ForumRetentionTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager txManager;
    @Autowired InMemoryObjectStorage storage;
    @Autowired Assets assets;
    @Autowired SpaceStore spaces;
    @Autowired TopicStore topics;
    @Autowired PostStore posts;
    @Autowired ReportStore reports;
    @Autowired AttachmentStore attachments;
    @Autowired ForumJobs jobs;
    @Autowired ForumProperties props;

    /** Institución con un curso, un espacio, un tema y {@code n} mensajes; devuelve los ids de los mensajes. */
    record Seed(TestFixtures.ProvisionedTenant t, List<UUID> postIds) { }

    Seed seed(String slug, int n) {
        TestFixtures.ProvisionedTenant t = fixtures.provision(slug);
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        UUID courseId = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"RT1\",\"fullName\":\"Retención\"}"), "$.id"));
        SpaceView space = TenantContext.runAs(t.tenantId(), () -> spaces.ensureWall(courseId, null, false, Instant.now()));
        UUID topicId = UUID.randomUUID();
        List<UUID> ids = new java.util.ArrayList<>();
        TenantContext.runAs(t.tenantId(), () -> {
            topics.insert(topicId, space.id(), "GENERAL", "Tema", t.adminUserId());
            for (int i = 0; i < n; i++) {
                UUID id = UUID.randomUUID();
                ids.add(id);
                posts.insert(id, topicId, null, 0, t.adminUserId(), "Mensaje " + i);
            }
            return null;
        });
        return new Seed(t, ids);
    }

    <T> T sql(TestFixtures.ProvisionedTenant t, Function<JdbcTemplate, T> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(jdbc);
        });
    }

    /** Reporta el mensaje y lo deja con {@code resolvedDaysAgo} días de resuelto (null = pendiente). */
    UUID report(Seed s, UUID postId, Integer resolvedDaysAgo) {
        TenantContext.runAs(s.t().tenantId(), () -> { reports.insert(postId, s.t().adminUserId(), "spam"); return null; });
        return sql(s.t(), j -> {
            UUID id = j.queryForObject("SELECT id FROM forum_report WHERE post_id = ?", UUID.class, postId);
            if (resolvedDaysAgo != null) {
                j.update("UPDATE forum_report SET resolved_at = now() - make_interval(days => ?), resolved_by = ?, resolution = 'DISMISSED' WHERE id = ?",
                        resolvedDaysAgo, s.t().adminUserId(), id);
            }
            return id;
        });
    }

    List<UUID> reportIds(Seed s) { return sql(s.t(), j -> j.queryForList("SELECT id FROM forum_report", UUID.class)); }

    /** Asset FORUM_ATTACHMENT READY completado hace {@code ageHours} horas. */
    UUID readyAsset(Seed s, int ageHours) {
        byte[] bytes = "contenido".getBytes(StandardCharsets.UTF_8);
        UUID id = TenantContext.runAs(s.t().tenantId(), () -> {
            UploadTicket ticket = assets.requestUpload(new UploadRequest("a.png", "image/png", bytes.length,
                    UploadRequest.Visibility.PRIVATE, AssetPurpose.FORUM_ATTACHMENT), s.t().adminUserId());
            storage.put(ticket.uploadUrl().substring("memory://put/".length()), "image/png", bytes);
            assets.complete(ticket.assetId());
            return ticket.assetId();
        });
        sql(s.t(), j -> j.update("UPDATE asset SET completed_at = now() - make_interval(hours => ?) WHERE id = ?", ageHours, id));
        return id;
    }

    boolean assetExists(Seed s, UUID id) {
        return sql(s.t(), j -> j.queryForObject("SELECT count(*) FROM asset WHERE id = ?", Integer.class, id)) == 1;
    }

    @Test
    void cleanupDeletesOnlyOldResolvedReports() {
        Seed s = seed("ret-rep", 4);
        assertThat(props.reportRetention().toDays()).isEqualTo(90);
        UUID old = report(s, s.postIds().get(0), 100);
        UUID recent = report(s, s.postIds().get(1), 10);
        UUID pendingOld = report(s, s.postIds().get(2), null);
        sql(s.t(), j -> j.update("UPDATE forum_report SET created_at = now() - interval '200 days' WHERE id = ?", pendingOld));
        UUID edge = report(s, s.postIds().get(3), 89);

        TenantContext.runAs(s.t().tenantId(), () -> jobs.cleanup());

        assertThat(reportIds(s)).containsExactlyInAnyOrder(recent, pendingOld, edge).doesNotContain(old);
        TenantContext.runAs(s.t().tenantId(), () -> jobs.cleanup());
        assertThat(reportIds(s)).as("idempotente").hasSize(3);
    }

    @Test
    void orphanAssetsAreSweptButAttachedAreNot() {
        Seed s = seed("ret-orf", 1);
        UUID orphan = readyAsset(s, 25);
        UUID recentOrphan = readyAsset(s, 1);
        UUID attached = readyAsset(s, 48);
        TenantContext.runAs(s.t().tenantId(), () -> { attachments.insertAll(s.postIds().get(0), List.of(attached)); return null; });
        UUID otherPurpose = TenantContext.runAs(s.t().tenantId(), () -> assets.requestUpload(new UploadRequest("m.pdf", "application/pdf", 3,
                UploadRequest.Visibility.PRIVATE, AssetPurpose.COURSE_MATERIAL), s.t().adminUserId()).assetId());

        TenantContext.runAs(s.t().tenantId(), () -> jobs.cleanup());

        assertThat(assetExists(s, orphan)).isFalse();
        assertThat(assetExists(s, recentOrphan)).as("aún dentro de las 24 h").isTrue();
        assertThat(assetExists(s, attached)).as("adjunto a un mensaje").isTrue();
        assertThat(assetExists(s, otherPurpose)).as("otro propósito: no es del foro").isTrue();
        assertThat(storage.count()).as("objeto del huérfano borrado tras el commit; quedan 2").isEqualTo(2);
    }

    /**
     * Un adjunto que se confirma mientras corre el barrido no se pierde: el barrido toma el mismo bloqueo asesor por asset
     * que {@code attach}, espera a que el adjunto se confirme y vuelve a comprobar antes de borrar.
     */
    @Test
    void sweepDoesNotDeleteAnAssetBeingAttachedConcurrently() throws Exception {
        Seed s = seed("ret-race", 1);
        UUID asset = readyAsset(s, 48);
        UUID tenant = s.t().tenantId();
        JdbcTemplate monitor = new JdbcTemplate(dataSource);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<ForumJobs.Result> sweep = TenantContext.runAs(tenant, () -> new TransactionTemplate(txManager).execute(st -> {
                attachments.attach(s.postIds().get(0), List.of(asset), s.t().adminUserId());
                Future<ForumJobs.Result> f = pool.submit(() -> TenantContext.runAs(tenant, () -> jobs.cleanup()));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (monitor.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database()"
                        + " AND pid <> pg_backend_pid() AND wait_event_type = 'Lock'", Integer.class) == 0) {
                    if (System.nanoTime() > deadline) throw new AssertionError("el barrido nunca esperó al adjunto en curso");
                    Thread.onSpinWait();
                }
                return f;
            }));
            ForumJobs.Result result = sweep.get(10, TimeUnit.SECONDS);

            assertThat(result.orphanAssets()).isZero();
            assertThat(assetExists(s, asset)).as("el adjunto confirmado conserva su asset").isTrue();
            Integer rows = sql(s.t(), j -> j.queryForObject("SELECT count(*) FROM forum_attachment WHERE asset_id = ?", Integer.class, asset));
            assertThat(rows).as("la fila del adjunto sigue ahí").isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void schedulerContinuesAfterOneTenantFails() {
        Seed a = seed("ret-sa", 1);
        Seed b = seed("ret-sb", 1);
        UUID oldA = report(a, a.postIds().get(0), 100);
        UUID oldB = report(b, b.postIds().get(0), 100);
        TenantLookup tenants = mock(TenantLookup.class);
        when(tenants.activeTenantIds()).thenReturn(List.of(a.t().tenantId(), b.t().tenantId()));
        ForumJobs flaky = spy(new ForumJobs(reports, attachments, assets, props, txManager));
        doThrow(new IllegalStateException("boom")).doCallRealMethod().when(flaky).cleanup();

        new ForumScheduler(tenants, flaky).cleanup();

        assertThat(reportIds(a)).as("la que falló queda intacta").containsExactly(oldA);
        assertThat(reportIds(b)).as("la siguiente se limpia").doesNotContain(oldB).isEmpty();
    }
}
