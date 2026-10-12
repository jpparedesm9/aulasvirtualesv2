package cloud.aulasvirtuales.lms.forum;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Crea, para pruebas, una actividad de foro COMPLETA en un curso (regla R2 del plan) por la ruta real
 * ({@code POST /forum/activities}, política {@code OPEN}, consigna «Consigna de» y el título): sección publicada con su ítem FORUM
 * publicado, su {@code forum_space} de tipo {@code ACTIVITY} y su fila {@code forum_activity}. Reutilizable desde cualquier
 * paquete de pruebas del foro.
 *
 * <p>Uso: {@code new ForumActivityFixture(api, materials, dataSource, tenantId).create(courseId, teacherId, teacherToken, "Debate")}.
 * El docente debe tener {@code course:update} en el curso (rol {@code teacher} matriculado o el administrador). {@code teacherId}
 * se conserva por compatibilidad con las pruebas que ya la usan.
 */
public final class ForumActivityFixture {

    /** La actividad creada: su espacio, el ítem FORUM y la sección que lo contiene (ambos publicados). */
    public record Activity(UUID spaceId, UUID itemId, UUID sectionId) { }

    private final TenantApi api;

    /** {@code materials}, {@code dataSource} y {@code tenantId} ya no se usan (la actividad se crea por su ruta); se aceptan por compatibilidad. */
    public ForumActivityFixture(TenantApi api, Materials materials, DataSource dataSource, UUID tenantId) {
        this.api = api;
    }

    /** Crea la actividad completa y devuelve su espacio, ítem y sección. */
    public Activity create(UUID courseId, UUID teacherId, String teacherToken, String title) {
        var section = api.post(teacherToken, "/api/tenant/courses/" + courseId + "/sections", "{\"title\":\"Sección de " + title + "\"}");
        assertThat(section).hasStatus(201);
        UUID sectionId = UUID.fromString(TenantApi.json(section, "$.id"));
        assertThat(api.put(teacherToken, "/api/tenant/sections/" + sectionId + "/publication", "{\"status\":\"PUBLISHED\"}"))
                .hasStatusOk();

        var created = api.post(teacherToken, "/api/tenant/courses/" + courseId + "/forum/activities",
                "{\"sectionId\":\"%s\",\"title\":\"%s\",\"prompt\":\"Consigna de %s\",\"policy\":\"OPEN\"}".formatted(sectionId, title, title));
        assertThat(created).hasStatus(201);
        UUID spaceId = UUID.fromString(TenantApi.json(created, "$.spaceId"));
        UUID itemId = UUID.fromString(TenantApi.json(created, "$.itemId"));
        assertThat(api.put(teacherToken, "/api/tenant/items/" + itemId + "/publication", "{\"status\":\"PUBLISHED\"}"))
                .hasStatusOk();
        return new Activity(spaceId, itemId, sectionId);
    }

    /** Atajo: crea la actividad completa y devuelve solo el id de su espacio. */
    public UUID activitySpace(UUID courseId, UUID teacherId, String teacherToken, String title) {
        return create(courseId, teacherId, teacherToken, title).spaceId();
    }
}
