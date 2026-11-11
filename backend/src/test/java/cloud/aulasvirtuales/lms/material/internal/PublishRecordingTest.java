package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** {@link Materials#publishRecording}: un asset de vídeo ya listo se convierte en un ítem de vídeo S3 listo de la sección. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class PublishRecordingTest extends MaterialFlowSupport {

    @Autowired Materials materials;
    String otherCourse;

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    private <T> T asTeacher(Supplier<T> action) {
        var principal = new AuthenticatedPrincipal(UUID.fromString(teacherId), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return TenantContext.runAs(t.tenantId(), action);
    }

    /** Un asset COURSE_VIDEO READY, como el que deja la importación de una grabación. */
    private UUID readyAsset(long size) {
        UUID asset = UUID.randomUUID();
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'video/mp4', ?, 'clase.mp4', 'PRIVATE', 'READY', 'COURSE_VIDEO')""",
                asset, t.tenantId(), "t/" + t.tenantId() + "/prv/2026/" + asset, size));
        return asset;
    }

    private UUID publish(String sectionId, UUID asset, long size) {
        return asTeacher(() -> materials.publishRecording(UUID.fromString(courseId), UUID.fromString(sectionId), asset, "Clase 1", size, 3600,
                UUID.fromString(teacherId)));
    }

    private static void assertCode(Runnable r, ErrorCode code) {
        assertThatThrownBy(r::run).isInstanceOf(DomainException.class).extracting(e -> ((DomainException) e).code()).isEqualTo(code);
    }

    @Test
    void publishCreatesS3VideoItemReadyInSection() {
        String s = section("Semana 1");
        link(s, "Guía", "https://example.org/guia");
        UUID asset = readyAsset(5_000);

        UUID itemId = publish(s, asset, 5_000);

        assertThat(itemTitles(teacher, s)).containsExactly("Guía", "Clase 1");
        assertThat(itemVideo(itemId.toString(), "provider")).isEqualTo("S3");
        assertThat(itemVideo(itemId.toString(), "status")).isEqualTo("READY");
        assertThat(itemField(itemId, "position")).isEqualTo(1);
        assertThat(((Number) quota("videoBytesUsed")).longValue()).isEqualTo(5_000);
    }

    @Test
    void publishTwiceReturnsTheSameItem() {
        String s = section("Semana 1");
        UUID asset = readyAsset(5_000);
        UUID first = publish(s, asset, 5_000);

        UUID second = publish(s, asset, 5_000);

        assertThat(second).isEqualTo(first);
        assertThat(itemTitles(teacher, s)).containsExactly("Clase 1");
        assertThat(count("SELECT count(*) FROM media_video WHERE asset_id = ?", asset)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM course_item WHERE video_id IN (SELECT id FROM media_video WHERE asset_id = ?)", asset)).isEqualTo(1);
        assertThat(((Number) quota("videoBytesUsed")).longValue()).as("la cuota se cuenta una sola vez").isEqualTo(5_000);
    }

    @Test
    void publishTwiceIntoAnotherSectionOfTheSameCourseStillReturnsTheSameItem() {
        String s1 = section("Semana 1"), s2 = section("Semana 2");
        UUID asset = readyAsset(5_000);
        UUID first = publish(s1, asset, 5_000);

        assertThat(publish(s2, asset, 5_000)).isEqualTo(first);
        assertThat(itemTitles(teacher, s2)).isEmpty();
    }

    @Test
    void publishTheSameAssetInAnotherCourseIsConflict() {
        String s = section("Semana 1");
        UUID asset = readyAsset(5_000);
        publish(s, asset, 5_000);
        String foreignSection = otherCourseSection();

        assertThatThrownBy(() -> asAdminPublish(otherCourse, foreignSection, asset)).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.RECORDING_ALREADY_PUBLISHED);
        assertThat(count("SELECT count(*) FROM media_video WHERE asset_id = ?", asset)).isEqualTo(1);
    }

    private String otherCourseSection() {
        var other = api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}");
        assertThat(other).hasStatus(201);
        otherCourse = TenantApi.json(other, "$.id");
        var sec = api.post(admin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"Ajena\"}");
        assertThat(sec).hasStatus(201);
        return TenantApi.json(sec, "$.id");
    }

    private long count(String sql, Object... args) {
        long[] n = new long[1];
        tenantSql(jdbc -> n[0] = jdbc.queryForObject(sql, Long.class, args));
        return n[0];
    }

    @Test
    void thePublishedItemIsAHiddenDraftUntilTheTeacherPublishesIt() {
        String s = section("Semana 1");
        publishSection(s);
        UUID itemId = publish(s, readyAsset(5_000), 5_000);

        assertThat(itemField(itemId, "status")).isEqualTo("DRAFT");
        assertThat(itemTitles(student, s)).as("la sección está publicada y el ítem no").isEmpty();
        List<Object> seen = TenantApi.json(getMaterial(student, true), "$.sections[?(@.id=='" + s + "')].items[*].id");
        assertThat(seen).isEmpty();

        publishItem(itemId.toString());

        assertThat(TenantApi.<List<Object>>json(getMaterial(student, true), "$.sections[?(@.id=='" + s + "')].items[*].id"))
                .containsExactly(itemId.toString());
    }

    @Test
    void publishIntoOtherCourseSectionIs404() {
        String foreignSection = otherCourseSection();
        UUID asset = readyAsset(5_000);

        // la sección es de otro curso del mismo tenant: con permiso de edición sobre ambos, aun así 404
        assertThatThrownBy(() -> asAdminPublish(courseId, foreignSection, asset)).isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(((Number) quota("videoBytesUsed")).longValue()).isZero();
    }

    private UUID asAdminPublish(String course, String sectionId, UUID asset) {
        var principal = new AuthenticatedPrincipal(t.adminUserId(), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return TenantContext.runAs(t.tenantId(), () -> materials.publishRecording(UUID.fromString(course), UUID.fromString(sectionId), asset,
                "Clase 1", 5_000, null, t.adminUserId()));
    }

    @Test
    void publishRespectsVideoQuota() {
        setVideoQuota(10_000L, 1_000_000L);
        String s = section("Semana 1");
        publish(s, readyAsset(8_000), 8_000);
        UUID second = readyAsset(5_000);

        assertCode(() -> publish(s, second, 5_000), ErrorCode.QUOTA_EXCEEDED);

        assertThat(itemTitles(teacher, s)).containsExactly("Clase 1");
        assertThat(((Number) quota("videoBytesUsed")).longValue()).isEqualTo(8_000);
    }

    @Test
    void publishOverMaxVideoSizeIsUploadTooLarge() {
        setVideoQuota(1_000_000L, 4_000L);
        String s = section("Semana 1");

        assertCode(() -> publish(s, readyAsset(5_000), 5_000), ErrorCode.UPLOAD_TOO_LARGE);
        assertThat(itemTitles(teacher, s)).isEmpty();
    }

    @Test
    void publishRejectsAnAssetThatIsNotAReadyCourseVideo() {
        String s = section("Semana 1");
        UUID pending = UUID.randomUUID();
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'video/mp4', 10, 'x.mp4', 'PRIVATE', 'PENDING', 'COURSE_VIDEO')""",
                pending, t.tenantId(), "t/" + t.tenantId() + "/prv/2026/" + pending));

        UUID otherPurpose = UUID.randomUUID();
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'image/png', 10, 'x.png', 'PRIVATE', 'READY', 'EVENT_COVER')""",
                otherPurpose, t.tenantId(), "t/" + t.tenantId() + "/prv/2026/" + otherPurpose));

        assertCode(() -> publish(s, otherPurpose, 10), ErrorCode.NOT_FOUND);
        assertCode(() -> publish(s, pending, 10), ErrorCode.NOT_FOUND);
        assertCode(() -> publish(s, UUID.randomUUID(), 10), ErrorCode.NOT_FOUND);
        assertThat(itemTitles(teacher, s)).isEmpty();
    }

    /**
     * Ruling 1 del plan: aquí solo lo que es de material (lanza y no crea nada). Que la grabación quede lista en el calendario lo
     * comprueba la prueba de su importación.
     */
    @Test
    void aRecordingIsNotAutoPublishedIntoAClosedCourse() {
        String s = section("Semana 1");
        UUID asset = readyAsset(5_000);
        String period = closeCourse();

        assertCode(() -> TenantContext.runAs(t.tenantId(), () -> materials.publishRecordingAsSystem(UUID.fromString(courseId), UUID.fromString(s),
                asset, "Clase 1", 5_000, 3600, UUID.fromString(teacherId))), ErrorCode.COURSE_READ_ONLY);
        assertCode(() -> publish(s, asset, 5_000), ErrorCode.COURSE_READ_ONLY);
        assertThat(count("SELECT count(*) FROM media_video WHERE asset_id = ?", asset)).isZero();
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(((Number) quota("videoBytesUsed")).longValue()).isZero();

        periodStatus(period, "ACTIVE");
        UUID itemId = publish(s, asset, 5_000);

        assertThat(itemTitles(teacher, s)).containsExactly("Clase 1");
        assertThat(itemField(itemId, "status")).isEqualTo("DRAFT");
    }

    private Object itemField(UUID itemId, String field) {
        List<Object> v = TenantApi.json(getMaterial(teacher, false),
                "$.sections[*].items[?(@.id=='" + itemId + "')]." + field);
        return v.get(0);
    }
}
