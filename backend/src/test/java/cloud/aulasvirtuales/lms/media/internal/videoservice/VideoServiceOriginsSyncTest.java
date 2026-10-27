package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.storage.internal.BucketCorsPreparer;
import cloud.aulasvirtuales.lms.storage.internal.S3Clients;
import cloud.aulasvirtuales.lms.storage.internal.StorageConfigProvider;
import cloud.aulasvirtuales.lms.storage.internal.StorageProperties;
import cloud.aulasvirtuales.lms.storage.internal.StorageService;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TenantDomainTestData;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Sincronización de orígenes permitidos (spec §3.8). Los dominios propios VERIFIED que otras clases de test dejan en la BD compartida también
 * entran en la lista: las aserciones son relativas (contiene / no contiene / orden), nunca la lista exacta.
 */
class VideoServiceOriginsSyncTest extends AbstractIntegrationTest {

    static final String WILDCARD = "https://*.aulasvirtuales.cloud";
    static final String PUT_PATH = "/v1/allowed-origins";

    @Autowired VideoServiceOriginsSync sync;
    @Autowired VideoServiceConfigProvider config;
    @Autowired VideoServiceClients client;
    @Autowired TenantLookup tenants;
    @Autowired TenancyProperties tenancy;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    final FakeVideoService fake = FakeVideoService.get();
    TenantDomainTestData domains;
    UUID rootId;
    UUID suspended;

    @BeforeEach
    void setUp() {
        fake.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        VideoServiceTestSettings.configure(settings, rootId, fake.baseUrl());
        domains = new TenantDomainTestData(dataSource);
    }

    @AfterEach
    void tearDown() {
        domains.deleteAll();
        if (suspended != null) new JdbcTemplate(dataSource).update("UPDATE tenant SET status = 'ACTIVE' WHERE id = ?", suspended);
        VideoServiceTestSettings.clear(settings, rootId);
    }

    @Test
    void desiredHasWildcardFirstAndVerifiedCustomOnly() {
        UUID t = fixtures.provision("vso").tenantId();
        String verified = TenantDomainTestData.randomHost("ok");
        String pending = TenantDomainTestData.randomHost("pend");
        String failed = TenantDomainTestData.randomHost("fail");
        String sub = "vso-" + UUID.randomUUID().toString().substring(0, 8) + ".aulasvirtuales.cloud";
        domains.insert(t, verified, "CUSTOM", "VERIFIED");
        domains.insert(t, pending, "CUSTOM", "PENDING");
        domains.insert(t, failed, "CUSTOM", "FAILED");
        domains.insert(t, sub, "SUBDOMAIN", "VERIFIED");
        // una institución no activa no cuenta aunque su dominio esté verificado
        suspended = fixtures.provision("vsosus").tenantId();
        String ofSuspended = TenantDomainTestData.randomHost("susp");
        domains.insert(suspended, ofSuspended, "CUSTOM", "VERIFIED");
        new JdbcTemplate(dataSource).update("UPDATE tenant SET status = 'SUSPENDED' WHERE id = ?", suspended);

        List<String> desired = sync.desired();

        assertThat(desired.getFirst()).isEqualTo(WILDCARD);
        assertThat(desired).contains("https://" + verified)
                .doesNotContain("https://" + pending, "https://" + failed, "https://" + sub, "https://" + ofSuspended)
                // el comodín no cubre el dominio desnudo, pero el dominio base es de plataforma: no se reproduce vídeo ahí (spec §3.8)
                .doesNotContain("https://aulasvirtuales.cloud")
                .doesNotHaveDuplicates()
                .hasSizeLessThanOrEqualTo(50);
        assertThat(desired.subList(1, desired.size())).isSorted();
        assertThat(tenants.verifiedCustomHostnames()).contains(verified).doesNotContain(pending, failed, sub, ofSuspended);
    }

    @Test
    void syncPutsOnlyWhenDifferent() {
        domains.insert(fixtures.provision("vsput").tenantId(), TenantDomainTestData.randomHost("put"), "CUSTOM", "VERIFIED");

        SyncResult first = sync.sync();
        SyncResult second = sync.sync();

        assertThat(fake.count("PUT", PUT_PATH)).isEqualTo(1);
        assertThat(first.changed()).isTrue();
        assertThat(second.changed()).isFalse();
        assertThat(fake.origins()).isEqualTo(sync.desired());
        assertThat(second.origins()).isEqualTo(sync.desired());
        assertThat(second.max()).isEqualTo(50);
        assertThat(sync.lastSync()).hasValueSatisfying(s -> {
            assertThat(s.failed()).isFalse();
            assertThat(s.count()).isEqualTo(sync.desired().size());
        });
        assertThat(settings.recentAudit(20)).anyMatch(e -> "videoservice.origins.sync".equals(e.action())
                && e.detail().contains("changed=true") && e.detail().contains("count=" + sync.desired().size())
                && e.detail().contains("cors=skipped"));   // sin S3 configurado en los tests
    }

    @Test
    void sameListInAnotherOrderIsNotRewritten() {
        List<String> reversed = new ArrayList<>(sync.desired());
        java.util.Collections.reverse(reversed);
        fake.setOrigins(reversed);
        assertThat(sync.sync().changed()).isFalse();
        assertThat(fake.count("PUT", PUT_PATH)).isZero();
    }

    @Test
    void overflowSendsFirst50AndAudits() {
        UUID t = fixtures.provision("vsovf").tenantId();
        for (int i = 0; i < 51; i++) domains.insert(t, TenantDomainTestData.randomHost("o" + i), "CUSTOM", "VERIFIED");

        SyncResult r = sync.sync();

        assertThat(r.overflow()).isTrue();
        assertThat(r.changed()).isTrue();
        assertThat(fake.origins()).hasSize(50).isEqualTo(sync.desired());
        assertThat(fake.origins().getFirst()).isEqualTo(WILDCARD);
        assertThat(sync.lastSync()).hasValueSatisfying(s -> assertThat(s.overflow()).isTrue());
        assertThat(settings.recentAudit(20)).anyMatch(e -> "videoservice.origins.overflow".equals(e.action()) && e.detail().contains("max=50"));
    }

    @Test
    void serviceFailureIsRecordedAndPropagated() {
        fake.failWith("GET", PUT_PATH, 503, "UNAVAILABLE");
        assertThatThrownBy(sync::sync).isInstanceOf(com.kiwikoders.video.VideoServiceException.class);
        assertThat(sync.lastSync()).hasValueSatisfying(s -> assertThat(s.failed()).isTrue());
    }

    @Test
    void changedListRewritesBucketCorsWithCustomDomains() {
        String custom = TenantDomainTestData.randomHost("cors");
        domains.insert(fixtures.provision("vscors").tenantId(), custom, "CUSTOM", "VERIFIED");
        S3Client s3 = mock(S3Client.class);
        StorageService storage = storageWith(s3);
        VideoServiceOriginsSync withS3 = new VideoServiceOriginsSync(config, client, tenants, tenancy, storage, settings);

        assertThat(withS3.sync().changed()).isTrue();

        ArgumentCaptor<PutBucketCorsRequest> c = ArgumentCaptor.forClass(PutBucketCorsRequest.class);
        verify(s3).putBucketCors(c.capture());
        assertThat(c.getValue().bucket()).isEqualTo("aulas-test");
        var rule = c.getValue().corsConfiguration().corsRules().getFirst();
        assertThat(rule.allowedOrigins()).startsWith("https://aulasvirtuales.cloud", WILDCARD).contains("https://" + custom);
        assertThat(rule.allowedMethods()).containsExactlyInAnyOrder("PUT", "GET", "HEAD");
        assertThat(settings.recentAudit(20)).anyMatch(e -> "videoservice.origins.sync".equals(e.action()) && e.detail().contains("cors=specific"));

        // sin cambios en la lista no se vuelve a tocar el bucket
        org.mockito.Mockito.clearInvocations(s3);
        assertThat(withS3.sync().changed()).isFalse();
        verify(s3, never()).putBucketCors(any(PutBucketCorsRequest.class));
    }

    @Test
    void aNewCustomDomainBeyondTheFirst50StillReachesTheBucket() {
        UUID t = fixtures.provision("vsc51").tenantId();
        for (int i = 0; i < 51; i++) domains.insert(t, TenantDomainTestData.randomHost("b" + i), "CUSTOM", "VERIFIED");
        S3Client s3 = mock(S3Client.class);
        VideoServiceOriginsSync withS3 = new VideoServiceOriginsSync(config, client, tenants, tenancy, storageWith(s3), settings);
        assertThat(withS3.sync().changed()).isTrue();
        org.mockito.Mockito.clearInvocations(s3);

        // ordena después de los 50 registrados: la lista del servicio no cambia, pero el bucket (hasta 100) debe incluirlo
        String late = "zzz-" + UUID.randomUUID().toString().substring(0, 8) + ".campus-ejemplo.edu";
        domains.insert(t, late, "CUSTOM", "VERIFIED");
        SyncResult r = withS3.sync();

        assertThat(r.changed()).isFalse();
        assertThat(r.overflow()).isTrue();
        ArgumentCaptor<PutBucketCorsRequest> c = ArgumentCaptor.forClass(PutBucketCorsRequest.class);
        verify(s3).putBucketCors(c.capture());
        assertThat(c.getValue().corsConfiguration().corsRules().getFirst().allowedOrigins()).contains("https://" + late);
        assertThat(settings.recentAudit(20)).anyMatch(e -> "videoservice.origins.sync".equals(e.action())
                && e.detail().contains("changed=false") && e.detail().contains("cors=specific"));
        assertThat(withS3.desiredTotal()).isGreaterThan(50);

        // y sin cambios en ninguna de las dos listas, nada
        org.mockito.Mockito.clearInvocations(s3);
        withS3.sync();
        verify(s3, never()).putBucketCors(any(PutBucketCorsRequest.class));
    }

    @Test
    void corsRuleJsonListsThePlatformOriginsAndTheCustomDomains() {
        String custom = TenantDomainTestData.randomHost("json");
        domains.insert(fixtures.provision("vsjson").tenantId(), custom, "CUSTOM", "VERIFIED");
        assertThat(sync.corsRuleJson()).startsWith("[{\"AllowedOrigins\":[\"https://aulasvirtuales.cloud\",\"" + WILDCARD + "\"")
                .contains("\"https://" + custom + "\"").contains("\"AllowedMethods\":[\"PUT\",\"GET\",\"HEAD\"]")
                .contains("\"AllowedHeaders\":[\"*\"]");
    }

    @Test
    void previewReadsTheCustomDomainsOnceAndMatchesTheSeparateViews() {
        String custom = TenantDomainTestData.randomHost("prev");
        domains.insert(fixtures.provision("vsprev").tenantId(), custom, "CUSTOM", "VERIFIED");
        OriginsSync.Preview p = sync.preview();
        assertThat(p.desired()).isEqualTo(sync.desired());
        assertThat(p.desiredTotal()).isEqualTo(sync.desiredTotal());
        assertThat(p.corsRuleJson()).isEqualTo(sync.corsRuleJson());

        TenantLookup counted = mock(TenantLookup.class);
        when(counted.verifiedCustomHostnames()).thenReturn(List.of(custom));
        OriginsSync.Preview q = new VideoServiceOriginsSync(config, client, counted, tenancy, mock(cloud.aulasvirtuales.lms.storage.Storage.class), settings)
                .preview();
        assertThat(q.desired()).containsExactly(WILDCARD, "https://" + custom);
        verify(counted, org.mockito.Mockito.times(1)).verifiedCustomHostnames();
    }

    /** {@link StorageService} real (regla CORS de {@link BucketCorsPreparer}) sobre un S3 simulado y configurado. */
    static StorageService storageWith(S3Client s3) {
        StorageProperties props = new StorageProperties("https://r2.example", "auto", "aulas-test", "AK", "SK", true, "", 1024, true);
        StorageConfigProvider cfg = mock(StorageConfigProvider.class);
        when(cfg.current()).thenReturn(props);
        S3Clients clients = mock(S3Clients.class);
        when(clients.requireConfigured()).thenReturn(new S3Clients.Holder(props, s3, mock(S3Presigner.class)));
        return new StorageService(cfg, clients, new BucketCorsPreparer(), "aulasvirtuales.cloud");
    }
}
