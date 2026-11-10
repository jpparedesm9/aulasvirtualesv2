package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** El respaldo de la institución lleva el avance de los estudiantes: restaurarlo lo devuelve. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class ProgressBackupTest extends MaterialFlowSupport {

    String linkItem;

    @BeforeEach
    void content() {
        String sectionId = section("Unidad 1");
        publishSection(sectionId);
        linkItem = link(sectionId, "Lectura", "https://example.com");
        publishItem(linkItem);
    }

    String base() { return "/api/tenant/courses/" + courseId; }

    private long count(String table) {
        long[] n = new long[1];
        tenantSql(j -> n[0] = j.queryForObject("SELECT count(*) FROM " + table, Long.class));
        return n[0];
    }

    private String backup() {
        var created = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
        assertThat(created).hasStatus(202);
        return TenantApi.json(created, "$.id");
    }

    private void restore(String backupId) {
        var restored = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(restored).hasStatus(202);
        String adminAfter = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(adminAfter, "/api/tenant/backups/" + TenantApi.json(restored, "$.id"))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
    }

    @Test
    void restoreBringsBackTheProgressOfEachStudent() {
        assertThat(api.post(student, base() + "/items/" + linkItem + "/progress/complete", "{}")).hasStatusOk();
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.done")).isEqualTo(1);
        String backupId = backup();

        // el avance se pierde después del respaldo
        assertThat(api.delete(student, base() + "/items/" + linkItem + "/progress/complete")).hasStatusOk();
        assertThat(TenantApi.<Integer>json(api.get(student, base() + "/progress"), "$.course.done")).isZero();

        restore(backupId);

        String studentAfter = api.login("alumna", "ClaveUser123");
        assertThat(TenantApi.<Integer>json(api.get(studentAfter, base() + "/progress"), "$.course.done")).isEqualTo(1);
        assertThat(count("item_progress WHERE completed_at IS NOT NULL")).isEqualTo(1);
    }

    @Test
    void progressOfAUserThatNoLongerExistsIsCarriedAsIs() {
        // item_progress.user_id no tiene clave foránea: puede quedar avance de una cuenta que ya no existe
        UUID ghost = UUID.randomUUID();
        tenantSql(j -> j.update("INSERT INTO item_progress (tenant_id, user_id, item_id, course_id) VALUES (?, ?, ?::uuid, ?::uuid)",
                t.tenantId(), ghost, linkItem, courseId));
        String backupId = backup();

        restore(backupId);

        assertThat(count("item_progress")).isEqualTo(1);
        long[] n = new long[1];
        tenantSql(j -> n[0] = j.queryForObject("SELECT count(*) FROM item_progress WHERE user_id = ?", Long.class, ghost));
        assertThat(n[0]).isEqualTo(1);
    }
}
