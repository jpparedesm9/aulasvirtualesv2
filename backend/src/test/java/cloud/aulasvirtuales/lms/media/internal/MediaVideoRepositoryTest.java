package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class MediaVideoRepositoryTest extends AbstractIntegrationTest {

    @Autowired Videos videos;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    int seq;

    void insert(TestFixtures.ProvisionedTenant t, String status, Long declared, Long size) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            jdbc.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, declared_size_bytes, size_bytes) "
                    + "VALUES (?, ?, 'VIDEO_SERVICE', ?, 'V', ?, ?, ?)",
                    UUID.randomUUID(), t.tenantId(), "vid_0000000000000000000000000" + (seq++ % 10), status, declared, size);
        });
    }

    @Test
    void videoBytesInUseCountsVideoServiceDeclaredWhilePendingAndDeclaredPlusSizeWhenReady() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("mvr");
        insert(t, "CREATED", 100L, null);
        insert(t, "UPLOADING", 200L, null);
        insert(t, "PROCESSING", 400L, null);
        insert(t, "READY", 1_000L, 600L);       // original + HLS
        insert(t, "READY", 50L, null);          // sin tamaño de renditions: solo lo declarado
        insert(t, "FAILED", 9_999L, null);      // no cuenta
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.videoBytesInUse())).isEqualTo(100L + 200L + 400L + 1_600L + 50L);
    }
}
