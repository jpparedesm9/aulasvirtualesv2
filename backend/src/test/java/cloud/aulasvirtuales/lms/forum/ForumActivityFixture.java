package cloud.aulasvirtuales.lms.forum;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Crea, para pruebas, una actividad de foro COMPLETA en un curso (regla R2 del plan): sección publicada con un ítem FORUM
 * publicado (vía {@link Materials#createActivityItem} como docente y las rutas normales de publicación del material), su
 * {@code forum_space} de tipo {@code ACTIVITY} y su fila {@code forum_activity} (política {@code OPEN}, consigna no vacía). El
 * espacio y la actividad se insertan por SQL con el rol de la aplicación y el tenant fijado (respeta la RLS), porque la ruta
 * que los crea llega en una tarea posterior. Reutilizable desde cualquier paquete de pruebas del foro.
 *
 * <p>Uso: {@code new ForumActivityFixture(api, materials, dataSource, tenantId).create(courseId, teacherId, teacherToken, "Debate")}.
 * El docente debe tener {@code course:update} en el curso (rol {@code teacher} matriculado o el administrador).
 */
public final class ForumActivityFixture {

    /** La actividad creada: su espacio, el ítem FORUM y la sección que lo contiene (ambos publicados). */
    public record Activity(UUID spaceId, UUID itemId, UUID sectionId) { }

    private final TenantApi api;
    private final Materials materials;
    private final DataSource dataSource;
    private final UUID tenantId;

    public ForumActivityFixture(TenantApi api, Materials materials, DataSource dataSource, UUID tenantId) {
        this.api = api;
        this.materials = materials;
        this.dataSource = dataSource;
        this.tenantId = tenantId;
    }

    /** Crea la actividad completa y devuelve su espacio, ítem y sección. Deja el contexto de seguridad limpio. */
    public Activity create(UUID courseId, UUID teacherId, String teacherToken, String title) {
        var section = api.post(teacherToken, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Sección de " + title + "\"}");
        assertThat(section).hasStatus(201);
        UUID sectionId = UUID.fromString(TenantApi.json(section, "$.id"));
        assertThat(api.put(teacherToken, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}"))
                .hasStatusOk();

        UUID itemId = asUser(teacherId, () -> materials.createActivityItem(courseId, sectionId, title));
        assertThat(api.put(teacherToken, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}"))
                .hasStatusOk();

        UUID spaceId = UUID.randomUUID();
        tenantSql(jdbc -> {
            jdbc.update("INSERT INTO forum_space (id, tenant_id, course_id, kind) VALUES (?, ?, ?, 'ACTIVITY')",
                    spaceId, tenantId, courseId);
            jdbc.update("INSERT INTO forum_activity (space_id, tenant_id, item_id, prompt, policy) VALUES (?, ?, ?, ?, 'OPEN')",
                    spaceId, tenantId, itemId, "Consigna de " + title);
        });
        return new Activity(spaceId, itemId, sectionId);
    }

    /** Atajo: crea la actividad completa y devuelve solo el id de su espacio. */
    public UUID activitySpace(UUID courseId, UUID teacherId, String teacherToken, String title) {
        return create(courseId, teacherId, teacherToken, title).spaceId();
    }

    private <T> T asUser(UUID userId, java.util.function.Supplier<T> action) {
        var principal = new AuthenticatedPrincipal(userId, tenantId, AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            return TenantContext.runAs(tenantId, action);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void tenantSql(java.util.function.Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenantId.toString());
            work.accept(jdbc);
        });
    }
}
