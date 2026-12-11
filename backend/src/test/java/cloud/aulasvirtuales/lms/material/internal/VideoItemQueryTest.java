package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.VideoItemView;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** {@link Materials#videoItem}: consulta pública del ítem de vídeo (proveedor, estado, duración, visibilidad). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoItemQueryTest extends VideoServiceFlowSupport {

    @Autowired Materials materials;

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    private <T> T as(String userId, Supplier<T> action) {
        var principal = new AuthenticatedPrincipal(UUID.fromString(userId), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return TenantContext.runAs(t.tenantId(), action);
    }

    private Optional<VideoItemView> query(String userId, String courseId, String itemId) {
        return as(userId, () -> materials.videoItem(UUID.fromString(courseId), UUID.fromString(itemId)));
    }

    private VideoItemView view(String userId, String itemId) { return query(userId, courseId, itemId).orElseThrow(); }

    private void setDuration(String itemId, Integer seconds) {
        UUID videoId = UUID.fromString((String) itemVideo(itemId, "videoId"));
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET duration_seconds = ? WHERE id = ?", seconds, videoId));
    }

    @Test
    void returnsS3VideoWithDurationAndStatus() {
        setVideoProvider(MediaProvider.S3);
        String s = section("Semana 1");
        String item = s3VideoItem(s, "clase.mp4", new byte[] {1, 2, 3});
        setDuration(item, 754);
        VideoItemView v = view(teacherId, item);
        assertThat(v.itemId()).hasToString(item);
        assertThat(v.sectionId()).hasToString(s);
        assertThat(v.provider()).isEqualTo(MediaProvider.S3);
        assertThat(v.status()).isEqualTo(VideoStatus.READY);
        assertThat(v.durationSeconds()).isEqualTo(754);
        assertThat(v.title()).isNotBlank();
    }

    @Test
    void durationMayBeNull() {
        setVideoProvider(MediaProvider.S3);
        String item = s3VideoItem(section("Semana 1"), "clase.mp4", new byte[] {1});
        assertThat(view(teacherId, item).durationSeconds()).isNull();
    }

    @Test
    void reportsProviderYoutubeAndVideoService() {
        String s = section("Semana 1");
        VideoItemView yt = view(teacherId, youtube(s, "https://youtu.be/dQw4w9WgXcQ"));
        assertThat(yt.provider()).isEqualTo(MediaProvider.YOUTUBE);
        assertThat(yt.status()).isEqualTo(VideoStatus.READY);
        VideoItemView uploaded = view(teacherId, serviceVideoItem(s, "clase.mp4", 1000));
        assertThat(uploaded.provider()).isEqualTo(MediaProvider.VIDEO_SERVICE);
        assertThat(uploaded.status()).isEqualTo(VideoStatus.CREATED);
    }

    @Test
    void returnsEmptyForNonVideoItems() {
        String s = section("Semana 1");
        String link = link(s, "Guía", "https://example.org/guia");
        String file = uploadFile(s, "a.txt", "text/plain", new byte[] {1});
        String forum = as(teacherId, () -> materials.createActivityItem(UUID.fromString(courseId), UUID.fromString(s), "Foro")).toString();
        assertThat(query(teacherId, courseId, link)).isEmpty();
        assertThat(query(teacherId, courseId, file)).isEmpty();
        assertThat(query(teacherId, courseId, forum)).isEmpty();
        assertThat(query(teacherId, courseId, UUID.randomUUID().toString())).isEmpty();
    }

    @Test
    void returnsEmptyForAnotherCoursesItem() {
        String item = youtube(section("Semana 1"), "https://youtu.be/dQw4w9WgXcQ");
        String other = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/courses/" + other + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(teacherId))).hasStatus(201);
        assertThat(query(teacherId, other, item)).isEmpty();
    }

    @Test
    void visibleToCurrentUserFollowsPublication() {
        String s = section("Semana 1");
        String item = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        assertThat(view(teacherId, item).visibleToCurrentUser()).isTrue();
        assertThat(view(studentId, item).visibleToCurrentUser()).isFalse();   // borrador
        publishItem(item);
        assertThat(view(studentId, item).visibleToCurrentUser()).isFalse();   // sección aún en borrador
        publishSection(s);
        assertThat(view(studentId, item).visibleToCurrentUser()).isTrue();
    }

    @Test
    void otherTenantItemIsNotFound() {
        var other = fixtures.provision("oth");
        var otherApi = new TenantApi(mvc, other.host());
        String token = otherApi.login(other.adminEmail(), other.adminPassword());
        String oc = TenantApi.json(otherApi.post(token, "/api/tenant/courses", "{\"shortName\":\"X1\",\"fullName\":\"Otro\"}"), "$.id");
        String os = TenantApi.json(otherApi.post(token, "/api/tenant/courses/" + oc + "/sections", "{\"title\":\"S\"}"), "$.id");
        var r = otherApi.post(token, "/api/tenant/sections/" + os + "/items", "{\"kind\":\"VIDEO\",\"url\":\"https://youtu.be/dQw4w9WgXcQ\"}");
        assertThat(r).hasStatus(201);
        String foreignItem = TenantApi.json(r, "$.id");
        assertThat(query(teacherId, courseId, foreignItem)).isEmpty();   // RLS: el ítem de otra institución no existe
    }
}
