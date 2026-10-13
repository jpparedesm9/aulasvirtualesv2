package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class ItemProgressSchemaTest extends MaterialFlowSupport {

    @Test
    void rowsAreIsolatedByTenantAndCascadeWithTheItem() {
        String s = section("S1");
        String item = link(s, "Enlace", "https://example.com");
        UUID itemId = UUID.fromString(item);
        UUID user = UUID.fromString(studentId);
        tenantSql(j -> j.update("""
                INSERT INTO item_progress (tenant_id, user_id, item_id, course_id)
                VALUES (?, ?, ?, ?)""", t.tenantId(), user, itemId, UUID.fromString(courseId)));
        tenantSql(j -> assertThat(j.queryForObject("SELECT count(*) FROM item_progress", Integer.class)).isEqualTo(1));

        // otra institución no ve la fila (RLS)
        var other = fixtures.provision("other");
        tenantSql(other.tenantId(), j -> assertThat(j.queryForObject("SELECT count(*) FROM item_progress", Integer.class)).isZero());

        // borrar el ítem borra su progreso
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        tenantSql(j -> assertThat(j.queryForObject("SELECT count(*) FROM item_progress", Integer.class)).isZero());
    }
}
