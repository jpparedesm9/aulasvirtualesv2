package cloud.aulasvirtuales.lms.media.internal.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.DocumentConversionRequest;
import cloud.aulasvirtuales.lms.media.DocumentConversionView;
import cloud.aulasvirtuales.lms.media.DocumentConversions;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.DocumentsTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class DocumentSubmitTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired DocumentConversions conversions;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired InMemoryObjectStorage storage;
    @Autowired TestFixtures fixtures;

    final FakeVideoService fake = FakeVideoService.get();
    UUID actor;
    JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        fake.reset();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM media_document_job");
        actor = BunnyTestSettings.rootId(dataSource);
        DocumentsTestSettings.configure(settings, actor, fake.baseUrl());
    }

    @AfterEach
    void clear() {
        DocumentsTestSettings.clear(settings, actor);
    }

    static byte[] pdf(int size) {
        byte[] b = new byte[size];
        new Random(7).nextBytes(b);
        return b;
    }

    static DocumentConversionRequest request(String filename, String contentType, byte[] bytes, UUID tenantId, Boolean ocr) {
        return new DocumentConversionRequest(filename, contentType, bytes.length, new ByteArrayResource(bytes), tenantId, "ref-1", ocr);
    }

    DocumentConversionView submit(Boolean ocr) {
        return conversions.request(request("apuntes.pdf", "application/pdf", pdf(2048), null, ocr));
    }

    Map<String, Object> row(UUID id) { return jdbc.queryForMap("SELECT * FROM media_document_job WHERE id = ?", id); }

    @Test
    void submitCreatesUploadsAndCompletes() {
        byte[] content = pdf(2048);
        Instant before = Instant.now();

        DocumentConversionView v = conversions.request(request("apuntes.pdf", "Application/PDF; charset=binary", content, null, null));

        assertThat(v.status()).isEqualTo("PROCESSING");
        assertThat(v.ocr()).isTrue();
        assertThat(v.contentType()).isEqualTo("application/pdf");
        assertThat(v.storagePrefix()).isEqualTo("platform/prv/documents/" + v.id() + "/");
        JsonNode body = fake.documentCreateBodies().getLast();
        assertThat(body.path("externalId").asString()).isEqualTo(v.id().toString());
        assertThat(body.path("expiresInDays").asInt()).isEqualTo(7);
        assertThat(body.path("options").path("outputs").values().stream().map(JsonNode::asString)).containsExactly("json", "md", "images");
        assertThat(body.path("options").path("ocr").asString()).isEqualTo("force");
        assertThat(body.path("source").path("upload").path("filename").asString()).isEqualTo("apuntes.pdf");
        assertThat(body.path("source").path("upload").path("sizeBytes").asLong()).isEqualTo(2048);
        FakeVideoService.FakeDocument d = fake.documents().getFirst();
        assertThat(d.uploaded).isEqualTo(content);
        assertThat(d.uploadHeaders).containsEntry("content-type", "application/pdf").containsEntry("x-amz-meta-fake", "signed-header")
                .doesNotContainKey("authorization");
        assertThat(d.status).isEqualTo("processing");
        Map<String, Object> row = row(v.id());
        assertThat(row.get("remote_id")).isEqualTo(d.id);
        Instant next = ((java.sql.Timestamp) row.get("next_check_at")).toInstant();
        assertThat(next).isBetween(before.plusSeconds(10), Instant.now().plusSeconds(20));
        assertThat(row.get("submitted_at")).isNotNull();
    }

    @Test
    void ocrOffSendsOff() {
        submit(false);
        settings.update(actor, Map.of(SettingKeys.DOCUMENTS_OCR, "off"));
        DocumentConversionView byDefault = submit(null);

        assertThat(byDefault.ocr()).isFalse();
        assertThat(fake.documentCreateBodies()).hasSize(2)
                .allSatisfy(b -> assertThat(b.path("options").path("ocr").asString()).isEqualTo("off"));
        assertThat(fake.requests()).noneSatisfy(r -> assertThat(r.body()).contains("\"auto\""));
    }

    @Test
    void serviceFailureLeavesJobFailed() {
        fake.failWith("POST", "/v1/documents", 422, "OCR_NOT_AVAILABLE");

        DocumentConversionView v = submit(true);

        assertThat(v.status()).isEqualTo("FAILED");
        assertThat(v.errorCode()).isEqualTo("OCR_NOT_AVAILABLE");
        assertThat(v.finishedAt()).isNotNull();
    }

    @Test
    void uploadFailureDeletesTheRemoteDocument() {
        fake.failWith("PUT", "/upload/*", 403, "SignatureDoesNotMatch");

        DocumentConversionView v = submit(true);

        assertThat(v.status()).isEqualTo("FAILED");
        assertThat(v.errorCode()).isEqualTo("UPLOAD_HTTP_403");
        assertThat(fake.documents().getFirst().deleted).isTrue();
        assertThat(fake.documents().getFirst().filesDeleted).isTrue();
        assertThat(row(v.id()).get("remote_deleted")).isEqualTo(true);
    }

    @Test
    void uploadUrlOutsideHttpsAndTheApiOriginIsRefused() {
        fake.uploadOrigin("http://127.0.0.2:9");

        DocumentConversionView v = submit(true);

        assertThat(v.status()).isEqualTo("FAILED");
        assertThat(v.errorCode()).isEqualTo("UPLOAD_URL_NOT_ALLOWED");
    }

    @Test
    void rejectsUnsupportedType() {
        assertThatThrownBy(() -> conversions.request(request("a.zip", "application/zip", pdf(10), null, null)))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.DOCUMENT_FILE_INVALID));
        assertThatThrownBy(() -> conversions.request(request("a.pdf", "application/pdf", new byte[0], null, null)))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.DOCUMENT_FILE_INVALID));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM media_document_job", Integer.class)).isZero();
    }

    @Test
    void typeIsTakenFromTheExtensionWhenTheBrowserSendsNone() {
        DocumentConversionView v = conversions.request(request("C:\\tmp\\notas.docx", "application/octet-stream", pdf(10), null, null));

        assertThat(v.contentType()).isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        assertThat(v.filename()).isEqualTo("notas.docx");
    }

    @Test
    void typeIsTakenFromTheExtensionWhenTheBrowserSendsAnAlias() {
        assertThat(conversions.request(request("datos.csv", "application/vnd.ms-excel", pdf(10), null, null)).contentType())
                .isEqualTo("text/csv");
        assertThat(conversions.request(request("notas.md", "text/x-markdown", pdf(10), null, null)).contentType())
                .isEqualTo("text/markdown");
    }

    @Test
    void notConfigured() {
        DocumentsTestSettings.clear(settings, actor);

        assertThatThrownBy(() -> submit(null))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.DOCUMENTS_NOT_CONFIGURED));
    }

    @Test
    void tenantScoping() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("docsub");
        DocumentConversionView mine = conversions.request(request("a.pdf", "application/pdf", pdf(10), t.tenantId(), null));
        DocumentConversionView platform = submit(null);

        assertThat(mine.storagePrefix()).isEqualTo("t/" + t.tenantId() + "/prv/documents/" + mine.id() + "/");
        assertThat(conversions.find(mine.id(), t.tenantId())).isPresent();
        assertThat(conversions.find(mine.id(), UUID.randomUUID())).isEmpty();
        assertThat(conversions.find(mine.id(), null)).isEmpty();
        assertThat(conversions.find(platform.id(), t.tenantId())).isEmpty();
        assertThat(conversions.list(null, 50)).extracting(DocumentConversionView::id).containsExactly(platform.id());
        assertThat(conversions.list(t.tenantId(), 50)).extracting(DocumentConversionView::id).containsExactly(mine.id());

        conversions.delete(mine.id(), null);
        assertThat(conversions.find(mine.id(), t.tenantId())).isPresent();
    }

    @Test
    void deleteRemovesRowFilesAndCancelsTheRemoteJob() {
        DocumentConversionView v = submit(null);
        storage.put(v.storagePrefix() + "document.md", "text/markdown", "x".getBytes());

        conversions.delete(v.id(), null);

        assertThat(conversions.find(v.id(), null)).isEmpty();
        assertThat(storage.listKeys(v.storagePrefix())).isEmpty();
        assertThat(fake.documents().getFirst().deleted).isTrue();
        assertThat(fake.documents().getFirst().filesDeleted).isTrue();
    }

    @Test
    void noSecretOrSignedUrlInRowsOrLogs(CapturedOutput output) {
        submit(true);
        fake.failWith("PUT", "/upload/*", 403, "SignatureDoesNotMatch");
        submit(true);

        String rows = String.join("\n", jdbc.queryForList("SELECT row_to_json(j)::text FROM media_document_job j", String.class));
        for (String text : new String[] {rows, output.getAll()}) {
            assertThat(text).doesNotContain(DocumentsTestSettings.API_KEY).doesNotContain(DocumentsTestSettings.WEBHOOK_SECRET)
                    .doesNotContain("X-Amz-").doesNotContain("SECRETSIG").doesNotContain("/upload/doc_");
        }
    }
}
