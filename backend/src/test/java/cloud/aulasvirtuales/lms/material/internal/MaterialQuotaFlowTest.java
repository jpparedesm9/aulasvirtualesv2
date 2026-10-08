package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialQuotaFlowTest extends MaterialFlowSupport {

    static final String PDF = "application/pdf";

    @Autowired PlatformSettings settings;
    @Autowired DataSource rawDataSource;
    @Autowired QuotaService quotas;
    @Autowired JdbcTemplate appJdbc;
    @Autowired PlatformTransactionManager txManager;

    UUID root() {
        return JdbcClient.create(rawDataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
    }

    @AfterEach
    void clearDefaults() {
        for (String k : SettingKeys.MATERIAL_DEFAULTS) settings.clear(root(), k);
    }

    String quota() { return "/api/tenant/courses/" + courseId + "/material/quota"; }

    @Test
    void quotaShowsFactoryDefaultsAndIsOnlyForEditors() {
        var r = api.get(teacher, quota());
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);
        assertThat(r).bodyJson().extractingPath("$.fileBytesLimit").isEqualTo(5_368_709_120L);
        assertThat(r).bodyJson().extractingPath("$.maxFileBytes").isEqualTo(209_715_200);
        assertThat(api.get(student, quota())).hasStatus(403);
    }

    @Test
    void ticketsAreSignedForPrivateMaterial() {
        var r = requestTicket(teacher, "guia.pdf", PDF, 4);
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.uploadUrl").asString().startsWith("memory://put/t/" + t.tenantId() + "/prv/");
        assertThat(requestTicket(student, "guia.pdf", PDF, 4)).hasStatus(403);
        assertThat(requestTicket(teacher, "clase.mp4", "video/mp4", 4)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
    }

    @Test
    void tooLargeFilesAreRejectedBeforeUploading() {
        var r = requestTicket(teacher, "enorme.pdf", PDF, 209_715_201L);
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("UPLOAD_TOO_LARGE");
        assertThat(r).bodyJson().extractingPath("$.maxBytes").isEqualTo(209_715_200);
    }

    @Test
    void institutionQuotaWinsOverDefaultsAndReportsWhatIsLeft() {
        setQuota(1_000L, null);
        var r = requestTicket(teacher, "grande.pdf", PDF, 2_000);
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(r).bodyJson().extractingPath("$.availableBytes").isEqualTo(1000);
        assertThat(r).bodyJson().extractingPath("$.limitBytes").isEqualTo(1000);
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.fileBytesLimit").isEqualTo(1000);
        assertThat(requestTicket(teacher, "chico.pdf", PDF, 900)).hasStatus(201);
    }

    @Test
    void platformDefaultsApplyWhenTheInstitutionHasNoOverride() {
        settings.update(root(), Map.of(SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES, "1000"));
        assertThat(requestTicket(teacher, "a.pdf", PDF, 1_001)).hasStatus(422);
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.maxFileBytes").isEqualTo(1000);
        setQuota(null, 5_000L);
        assertThat(requestTicket(teacher, "a.pdf", PDF, 1_001)).hasStatus(201);
    }

    @Test
    void messagesCarryTheFormattedAmountWithoutPlaceholders() {
        setQuota(1_234_567L, null);
        var r = requestTicket(teacher, "grande.pdf", PDF, 2_000_000);
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.detail").asString().containsPattern("1\\D234\\D567").doesNotContain("{0}");
        var big = requestTicket(teacher, "enorme.pdf", PDF, 209_715_201L);
        assertThat(big).bodyJson().extractingPath("$.detail").asString().containsPattern("209\\D715\\D200").doesNotContain("{0}");
    }

    @Test
    void recheckAfterUploadReportsWhatWasLeftBeforeTheJustCompletedFile() {
        setQuota(10L, null);
        insertReadyAsset(6);
        insertReadyAsset(6);
        DomainException e = TenantContext.runAs(t.tenantId(), () -> {
            try {
                quotas.checkAfterUpload(6);
                return null;
            } catch (DomainException ex) {
                return ex;
            }
        });
        assertThat(e).isNotNull();
        assertThat(e.code()).isEqualTo(ErrorCode.QUOTA_EXCEEDED);
        assertThat(e.properties()).containsEntry("availableBytes", 4L).containsEntry("limitBytes", 10L);
    }

    /** Dos finalizaciones simultáneas bajo el bloqueo de institución: solo cabe una (la segunda ve el uso de la primera). */
    @Test
    void institutionLockSerializesQuotaReservations() throws Exception {
        setQuota(10L, null);
        int threads = 2;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        try {
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    TenantContext.runAs(t.tenantId(), () -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
                        quotas.lockInstitution();
                        if (quotas.current().fileBytesUsed() + 6 <= quotas.current().fileBytesLimit()) {
                            sleep(300);
                            insertReadyAssetInCurrentTx(6);
                            accepted.incrementAndGet();
                        }
                    }));
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(accepted.get()).isEqualTo(1);
        assertThat(TenantContext.runAs(t.tenantId(), () -> quotas.current().fileBytesUsed())).isEqualTo(6L);
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void insertReadyAssetInCurrentTx(long size) {
        appJdbc.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'application/pdf', ?, 'x.pdf', 'PRIVATE', 'READY', 'COURSE_MATERIAL')""",
                UUID.randomUUID(), t.tenantId(), "k/" + UUID.randomUUID(), size);
    }

    private void insertReadyAsset(long size) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'application/pdf', ?, 'x.pdf', 'PRIVATE', 'READY', 'COURSE_MATERIAL')""",
                UUID.randomUUID(), t.tenantId(), "k/" + UUID.randomUUID(), size));
    }
}
