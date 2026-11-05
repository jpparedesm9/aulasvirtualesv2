package cloud.aulasvirtuales.lms.material;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V40: apartado del ítem ({@code course_item.block}) y unidad del evento ({@code event.section_id}, SET NULL al borrar la sección). */
class V40MigrationTest extends AbstractIntegrationTest {
    @Autowired JdbcTemplate jdbc;   // rol de runtime (aulas_app), sin tenant en sesión
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;

    /** Conexión del dueño (superusuario en pruebas: se salta la RLS) con app.tenant_id fijado: todo filtra por tenant_id. */
    private <T> T owner(UUID tenant, Function<JdbcTemplate, T> body) {
        try (var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true)) {
            var j = new JdbcTemplate(ds);
            j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
            return body.apply(j);
        }
    }

    /** Curso con una sección; devuelve {curso, sección}. */
    private UUID[] courseWithSection(JdbcTemplate j, UUID tenant) {
        UUID course = UUID.randomUUID(), section = UUID.randomUUID();
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, ?::ltree) RETURNING id", Long.class,
                tenant, "c" + course.toString().replace("-", ""));
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C40', 'Curso 40')", course, tenant, node);
        j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'Unidad 1', 0)", section, tenant, course);
        return new UUID[] {course, section};
    }

    @Test
    void migrationHeaderIsAdditive() throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("db/migration/V40__unidades_apartados.sql")) {
            assertThat(in).as("V40__unidades_apartados.sql en el classpath").isNotNull();
            String first = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().findFirst().orElse("");
            assertThat(first).isEqualTo("-- compat: additive");
        }
    }

    @Test
    void itemBlockDefaultsAndCheck() {
        var t = fixtures.provision("v40a");
        owner(t.tenantId(), j -> {
            UUID[] cs = courseWithSection(j, t.tenantId());
            UUID item = UUID.randomUUID();
            // LINK y no FILE: course_item_kind_ck exige asset_id en FILE; el apartado no depende del tipo salvo en las actividades
            j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, link_url) "
                    + "VALUES (?, ?, ?, ?, 'LINK', 'Guía', 0, 'https://example.org')",
                    item, t.tenantId(), cs[0], cs[1]);
            assertThat(j.queryForObject("SELECT block FROM course_item WHERE id = ?", String.class, item)).isEqualTo("RESOURCES");
            assertThatThrownBy(() -> j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, link_url, block) "
                    + "VALUES (?, ?, ?, ?, 'LINK', 'Otro', 1, 'https://example.org', 'OTRO')", UUID.randomUUID(), t.tenantId(), cs[0], cs[1]))
                    .isInstanceOf(DataIntegrityViolationException.class);
            return null;
        });
    }

    @Test
    void eventSectionFkSetsNullOnDelete() {
        var t = fixtures.provision("v40b");
        owner(t.tenantId(), j -> {
            UUID[] cs = courseWithSection(j, t.tenantId());
            UUID ev = UUID.randomUUID();
            j.update("INSERT INTO event(id, tenant_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by, section_id) "
                    + "VALUES (?, ?, 'Clase en vivo', now(), 60, 'America/Guayaquil', 'ONLINE', 'https://x.test/meet', ?, ?)",
                    ev, t.tenantId(), t.adminUserId(), cs[1]);
            assertThat(j.queryForObject("SELECT section_id FROM event WHERE id = ?", UUID.class, ev)).isEqualTo(cs[1]);
            j.update("DELETE FROM course_section WHERE id = ?", cs[1]);
            assertThat(j.queryForObject("SELECT section_id IS NULL FROM event WHERE id = ?", Boolean.class, ev)).isTrue();
            return null;
        });
    }

    @Test
    void eventSectionIndexExists() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE indexname = 'event_section_idx'", Integer.class)).isEqualTo(1);
    }
}
