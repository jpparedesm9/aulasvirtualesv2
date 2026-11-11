package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Un curso de un periodo cerrado es de solo lectura para su material: ninguna escritura de secciones, ítems, publicación, subidas ni
 * transcripción responde (409 {@code COURSE_READ_ONLY}, después del permiso), y todas las lecturas siguen igual.
 */
@Import(MaterialFlowSupport.MemoryStorage.class)
class ReadOnlyCourseMaterialFlowTest extends MaterialFlowSupport {

    @Autowired Materials materials;

    String unit, otherUnit, guide, draft, notes, youTube, video, pendingVideo, looseAsset;
    UUID forum;

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    /** Material completo creado antes de cerrar: publicado y en borrador, archivo, vídeos y una subida de vídeo a medias. */
    @BeforeEach
    void content() {
        unit = section("Unidad 1");
        otherUnit = section("Unidad 2");
        publishSection(unit);
        guide = link(unit, "Guía", "https://example.org/guia");
        publishItem(guide);
        draft = link(unit, "Borrador", "https://example.org/borrador");
        notes = uploadFile(unit, "apuntes.pdf", "application/pdf", new byte[]{1, 2, 3, 4});
        publishItem(notes);
        youTube = youtube(unit, "https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        video = s3VideoItem(unit, "clase.mp4", new byte[]{1, 2, 3, 4, 5});
        publishItem(video);
        var pending = requestS3Video(teacher, unit, "pendiente.mp4", "video/mp4", 3);
        assertThat(pending).hasStatus(201);
        pendingVideo = TenantApi.json(pending, "$.itemId");
        storage.put(key(TenantApi.json(pending, "$.assetId")), "video/mp4", new byte[]{1, 2, 3});
        looseAsset = ticket(teacher, "otro.pdf", "application/pdf", 4);
        storage.put(key(looseAsset), "application/pdf", new byte[]{1, 2, 3, 4});
        forum = asTeacher(() -> materials.createActivityItem(course(), UUID.fromString(unit), "Foro de la unidad"));
    }

    private UUID course() { return UUID.fromString(courseId); }

    private <T> T asTeacher(Supplier<T> action) {
        var principal = new AuthenticatedPrincipal(UUID.fromString(teacherId), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return TenantContext.runAs(t.tenantId(), action);
    }

    private static void assertCode(Runnable r, ErrorCode code) {
        assertThatThrownBy(r::run).isInstanceOf(DomainException.class).extracting(e -> ((DomainException) e).code()).isEqualTo(code);
    }

    /**
     * Las escrituras del material como las hace la interfaz, con el token dado, en un orden que en un curso abierto deja todas en 2xx
     * (la sección «Unidad 2» se borra al final, después de mover la guía a ella).
     */
    private List<MvcTestResult> contentWrites(String token) {
        String c = "/api/tenant/courses/" + courseId;
        return List.of(
                api.post(token, c + "/sections", "{\"title\":\"Nueva\"}"),
                api.patch(token, "/api/tenant/sections/" + unit, "{\"title\":\"Otra\"}"),
                api.post(token, "/api/tenant/sections/" + unit + "/move", "{\"position\":1}"),
                api.put(token, "/api/tenant/sections/" + unit + "/publication", "{\"status\":\"DRAFT\"}"),
                api.post(token, "/api/tenant/sections/" + unit + "/items", "{\"kind\":\"LINK\",\"title\":\"Nuevo\",\"url\":\"https://example.org/n\"}"),
                api.post(token, "/api/tenant/sections/" + unit + "/items",
                        "{\"kind\":\"VIDEO\",\"title\":\"Otro\",\"url\":\"https://www.youtube.com/watch?v=dQw4w9WgXcQ\"}"),
                api.post(token, "/api/tenant/sections/" + unit + "/items", "{\"kind\":\"FILE\",\"assetId\":\"%s\",\"title\":\"Otro\"}".formatted(looseAsset)),
                api.patch(token, "/api/tenant/items/" + guide, "{\"title\":\"Otra guía\"}"),
                api.post(token, "/api/tenant/items/" + guide + "/move", "{\"sectionId\":\"%s\",\"position\":0}".formatted(otherUnit)),
                api.put(token, "/api/tenant/items/" + guide + "/publication", "{\"status\":\"DRAFT\"}"),
                api.put(token, "/api/tenant/items/" + youTube + "/publish-when-ready", "{\"enabled\":true}"),
                api.delete(token, "/api/tenant/items/" + draft),
                api.post(token, c + "/material/uploads", "{\"filename\":\"a.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":4}"),
                requestS3Video(token, unit, "nuevo.mp4", "video/mp4", 5),
                completeVideo(token, pendingVideo),
                api.delete(token, "/api/tenant/sections/" + otherUnit));
    }

    /** Puertas de vídeo que en un curso abierto responden su error de siempre: renovar una subida S3 (404) y transcribir un YouTube. */
    private List<MvcTestResult> videoGates(String token) {
        return List.of(
                api.post(token, "/api/tenant/items/" + pendingVideo + "/video-upload/renew", "{}"),
                api.post(token, "/api/tenant/items/" + youTube + "/knowledge/request", "{}"));
    }

    @Test
    void noContentWriteWorksInAReadOnlyCourse() {
        String before = TenantApi.body(getMaterial(teacher, false));
        closeCourse();

        contentWrites(teacher).forEach(MaterialFlowSupport::readOnly);
        videoGates(teacher).forEach(MaterialFlowSupport::readOnly);
        // la API del módulo (la usan tareas y foro para sus ítems de actividad) responde igual
        assertCode(() -> asTeacher(() -> materials.createActivityItem(course(), UUID.fromString(unit), "Otro foro")), ErrorCode.COURSE_READ_ONLY);
        assertCode(() -> asTeacher(() -> { materials.renameActivityItem(course(), forum, "Renombrado", ItemKind.FORUM); return null; }),
                ErrorCode.COURSE_READ_ONLY);

        assertThat(TenantApi.body(getMaterial(teacher, false))).as("nada cambió").isEqualTo(before);
    }

    @Test
    void theContentIsStillReadByEveryone() {
        String teacherView = TenantApi.body(getMaterial(teacher, false));
        String asStudent = TenantApi.body(getMaterial(teacher, true));
        String studentView = TenantApi.body(getMaterial(student, false));
        closeCourse();

        assertThat(TenantApi.body(getMaterial(teacher, false))).as("la docente sigue viendo sus borradores").isEqualTo(teacherView)
                .contains("Borrador").contains("pendiente");
        assertThat(TenantApi.body(getMaterial(teacher, true))).isEqualTo(asStudent);
        assertThat(TenantApi.body(getMaterial(student, false))).isEqualTo(studentView).contains("Guía").doesNotContain("Borrador");
        assertThat(api.get(student, "/api/tenant/items/" + notes + "/file")).hasStatusOk();
        assertThat(api.get(student, "/api/tenant/items/" + video + "/playback")).hasStatusOk();
        assertThat(asTeacher(() -> materials.activityItem(course(), forum, ItemKind.FORUM))).isPresent();
    }

    @Test
    void theQuotaIsStillRead() {
        closeCourse();
        assertThat(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota")).hasStatusOk();
    }

    @Test
    void withoutCourseUpdateTheAnswerIsStill403() {
        closeCourse();
        contentWrites(student).forEach(r -> assertThat(r).hasStatus(403));
        videoGates(student).forEach(r -> assertThat(r).hasStatus(403));
        assertThat(api.get(student, "/api/tenant/courses/" + courseId + "/material/quota")).hasStatus(403);
    }

    @Test
    void aCourseWithoutPeriodIsUntouched() {
        // otro curso de la institución, en un periodo cerrado: el nuestro, sin periodo, no se entera
        String closed = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"CERR\",\"fullName\":\"Cerrado\"}"), "$.id");
        String period = TenantApi.json(api.post(admin, "/api/tenant/periods", "{\"name\":\"Otro\"}"), "$.id");
        assertThat(api.patch(admin, "/api/tenant/courses/" + closed, "{\"periodId\":\"%s\"}".formatted(period))).hasStatusOk();
        periodStatus(period, "CLOSED");

        contentWrites(teacher).forEach(r -> assertThat(r.getResponse().getStatus()).as(r.getMvcResult().getRequest().getRequestURI()).isBetween(200, 299));
        List<MvcTestResult> gates = videoGates(teacher);
        assertThat(gates.get(0)).hasStatus(404);
        assertThat(TenantApi.body(gates.get(1))).doesNotContain("COURSE_READ_ONLY");
        asTeacher(() -> materials.createActivityItem(course(), UUID.fromString(unit), "Otro foro"));
        asTeacher(() -> { materials.renameActivityItem(course(), forum, "Renombrado", ItemKind.FORUM); return null; });
        assertThat(sectionTitles(teacher)).containsExactly("Otra", "Nueva");   // «Otra» movida tras «Unidad 2», que luego se borró
    }
}
