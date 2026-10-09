package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * Una sola fuente para el plazo «pendiente» (app.material.orphan-asset-age): la limpieza borra lo abandonado pasado ese plazo y la cuota
 * deja de contarlo en el mismo instante. Con el plazo en 48 h, algo pendiente desde hace 30 h sigue reservando cuota.
 */
@Import(MaterialFlowSupport.MemoryStorage.class)
@TestPropertySource(properties = "app.material.orphan-asset-age=PT48H")
class PendingTtlConfigTest extends MaterialFlowSupport {

    @Test
    void anS3UploadPendingFor30HoursStillCountsAgainstTheVideoQuota() {
        s3Video("CREATED", 100, null, 30);
        assertThat(quota("videoBytesUsed")).isEqualTo(100);
    }

    @Test
    void aFileTicketPendingFor30HoursStillCountsAgainstTheFileQuota() {
        setQuota(1_000L, null);
        UUID asset = UUID.randomUUID();
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose, created_at)
                VALUES (?, ?, ?, 'application/pdf', 900, 'g.pdf', 'PRIVATE', 'PENDING', 'COURSE_MATERIAL', now() - interval '30 hours')""",
                asset, t.tenantId(), "t/" + t.tenantId() + "/prv/2026/" + asset));
        assertThat(requestTicket(teacher, "otro.pdf", "application/pdf", 500)).hasStatus(409);
    }
}
