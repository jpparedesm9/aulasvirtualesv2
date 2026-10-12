package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Subida de adjuntos del foro: ticket → PUT a S3 (en memoria) → complete → adjuntar al mensaje (spec §6). */
class ForumAttachmentsFlowTest extends ForumFlowSupport {

    private static final byte[] PNG = "png-bytes".getBytes(StandardCharsets.UTF_8);

    private String attachments() { return forum() + "/attachments"; }

    private MvcTestResult ticket(String token, String filename, String contentType, long size) {
        return api.post(token, attachments(), "{\"filename\":\"%s\",\"contentType\":\"%s\",\"sizeBytes\":%d}"
                .formatted(filename, contentType, size));
    }

    private MvcTestResult complete(String token, String assetId) { return api.post(token, attachments() + "/" + assetId + "/complete", "{}"); }

    private String key(String assetId) { return "t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + assetId; }

    /** Ticket + PUT en memoria; devuelve el id del asset (sin completar). */
    private String uploaded(String token, String filename, String contentType, byte[] bytes) {
        var r = ticket(token, filename, contentType, bytes.length);
        assertThat(r).hasStatus(201);
        String assetId = TenantApi.json(r, "$.assetId");
        storage.put(key(assetId), contentType, bytes);
        return assetId;
    }

    @Test
    void studentRequestsTicketAndCompletes() {
        var r = ticket(student, "foto.png", "image/png", PNG.length);
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<String>json(r, "$.uploadUrl")).isNotBlank();
        assertThat(TenantApi.<String>json(r, "$.headers['Content-Type']")).isEqualTo("image/png");
        String assetId = TenantApi.json(r, "$.assetId");
        storage.put(key(assetId), "image/png", PNG);

        var done = complete(student, assetId);
        assertThat(done).hasStatusOk();
        assertThat(TenantApi.<String>json(done, "$.assetId")).isEqualTo(assetId);
        assertThat(TenantApi.<String>json(done, "$.filename")).isEqualTo("foto.png");
        assertThat(TenantApi.<String>json(done, "$.contentType")).isEqualTo("image/png");
        assertThat(TenantApi.<Integer>json(done, "$.sizeBytes")).isEqualTo(PNG.length);
        assertThat(complete(student, assetId)).hasStatusOk();   // idempotente
    }

    @Test
    void videoContentTypeIsRejected() {
        assertThat(ticket(student, "clase.mp4", "video/mp4", 100)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(ticket(student, "x.svg", "image/svg+xml", 100)).hasStatus(422);
    }

    @Test
    void oversizeIsRejected() {
        assertThat(ticket(student, "grande.pdf", "application/pdf", 10L * 1024 * 1024 + 1)).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(ticket(student, "justo.pdf", "application/pdf", 10L * 1024 * 1024)).hasStatus(201);
    }

    @Test
    void outsiderGets404() {
        assertThat(ticket(outsider, "foto.png", "image/png", 10)).hasStatus(404);
        String assetId = uploaded(student, "foto.png", "image/png", PNG);
        assertThat(complete(outsider, assetId)).hasStatus(404);
    }

    @Test
    void readOnlyCourseRejectsTicket409() {
        String assetId = uploaded(student, "foto.png", "image/png", PNG);
        Instant end = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(end))).hasStatusOk();
        assertThat(ticket(student, "foto.png", "image/png", 10)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("FORUM_READ_ONLY");
        assertThat(complete(student, assetId)).hasStatus(409);
    }

    @Test
    void otherUserCannotCompleteMyAsset() {
        String assetId = uploaded(student, "foto.png", "image/png", PNG);
        assertThat(complete(student2, assetId)).hasStatus(404);       // ni el docente: solo el dueño
        assertThat(complete(teacher, assetId)).hasStatus(404);
        assertThat(complete(student, UUID.randomUUID().toString())).hasStatus(404);
        // un asset de otro propósito de la misma persona tampoco se completa por aquí
        UUID material = attachment(t.tenantId(), studentId, "x.pdf", "application/pdf", false,
                cloud.aulasvirtuales.lms.storage.AssetPurpose.COURSE_MATERIAL);
        assertThat(complete(student, material.toString())).hasStatus(404);
        assertThat(complete(student, assetId)).hasStatusOk();
    }

    @Test
    void completeWithMismatchedObjectIsAssetInvalid() {
        var r = ticket(student, "foto.png", "image/png", PNG.length + 5);
        String assetId = TenantApi.json(r, "$.assetId");
        storage.put(key(assetId), "image/png", PNG);
        assertThat(complete(student, assetId)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        String missing = TenantApi.json(ticket(student, "b.png", "image/png", 5), "$.assetId");
        assertThat(complete(student, missing)).hasStatus(422);        // sin PUT
    }

    @Test
    void completedAssetCanBeAttachedToPost() {
        String assetId = uploaded(student, "foto.png", "image/png", PNG);
        assertThat(complete(student, assetId)).hasStatusOk();

        var created = createTopic(student, "GENERAL", "Con adjunto", "Mira la foto", List.of(UUID.fromString(assetId)));
        assertThat(created).hasStatus(201);
        String topicId = TenantApi.json(created, "$.topic.id");

        var detail = openTopic(student, topicId);
        assertThat(detail).hasStatusOk();
        assertThat(TenantApi.<String>json(detail, "$.posts[0].attachments[0].assetId")).isEqualTo(assetId);
        assertThat(TenantApi.<String>json(detail, "$.posts[0].attachments[0].filename")).isEqualTo("foto.png");
        assertThat(TenantApi.<String>json(detail, "$.posts[0].attachments[0].url")).isNotBlank();
    }

    @Test
    void attachmentDownloadUrlIsPresignedAndOnlyForViewers() {
        String assetId = uploaded(student, "foto.png", "image/png", PNG);
        assertThat(complete(student, assetId)).hasStatusOk();
        String topicId = TenantApi.json(createTopic(student, "GENERAL", "Con adjunto", "Mira", List.of(UUID.fromString(assetId))), "$.topic.id");

        var viewer = openTopic(student2, topicId);
        assertThat(viewer).hasStatusOk();
        assertThat(TenantApi.<String>json(viewer, "$.posts[0].attachments[0].url")).startsWith("memory://get/" + key(assetId));
        assertThat(openTopic(outsider, topicId)).hasStatus(404);
    }
}
