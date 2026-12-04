package cloud.aulasvirtuales.lms.media.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.internal.MediaService;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.DocumentsTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class VideoServiceWebhookDocumentsTest extends AbstractIntegrationTest {

    static final String DOC = "doc_01JB5K6A8B9C0D1E2F3G4H5J6K";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @MockitoSpyBean MediaService media;

    final FakeVideoService fake = FakeVideoService.get();
    JdbcTemplate jdbc;
    UUID actor;
    UUID job;

    @BeforeEach
    void setUp() {
        fake.reset();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM media_document_job");
        actor = BunnyTestSettings.rootId(dataSource);
        VideoServiceTestSettings.configure(settings, actor, fake.baseUrl());
        DocumentsTestSettings.configure(settings, actor, fake.baseUrl());
        job = UUID.randomUUID();
        jdbc.update("INSERT INTO media_document_job (id, filename, content_type, size_bytes, ocr, status, remote_id, storage_prefix, "
                + "submitted_at, next_check_at) VALUES (?, 'a.pdf', 'application/pdf', 1, true, 'PROCESSING', ?, ?, now(), "
                + "now() + interval '1 hour')", job, DOC, "platform/prv/documents/" + job + "/");
    }

    @AfterEach
    void clear() {
        DocumentsTestSettings.clear(settings, actor);
        VideoServiceTestSettings.clear(settings, actor);
    }

    static String body(String event, String documentId) {
        return "{\"event\":\"%s\",\"run\":1,\"document\":{\"id\":\"%s\"}}".formatted(event, documentId);
    }

    MvcTestResult send(String secret, String event, String body) {
        long ts = Instant.now().getEpochSecond();
        return mvc.post().uri("/api/webhooks/video-service").header("Host", "api.aulasvirtuales.cloud")
                .header("X-Video-Event", event).header("X-Video-Timestamp", Long.toString(ts))
                .header("X-Video-Signature", FakeVideoService.sign(secret, ts, body))
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    boolean due() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT next_check_at <= now() FROM media_document_job WHERE id = ?",
                Boolean.class, job));
    }

    String status() { return jdbc.queryForObject("SELECT status FROM media_document_job WHERE id = ?", String.class, job); }

    @Test
    void documentEventSignedWithVideoSecretMarksJobDue() {
        assertThat(send(FakeVideoService.WEBHOOK_SECRET, "document.ready", body("document.ready", DOC))).hasStatus(200);
        assertThat(due()).isTrue();
    }

    @Test
    void documentEventSignedWithDocumentsSecretMarksJobDue() {
        assertThat(DocumentsTestSettings.WEBHOOK_SECRET).isNotEqualTo(FakeVideoService.WEBHOOK_SECRET);
        assertThat(send(DocumentsTestSettings.WEBHOOK_SECRET, "document.ready", body("document.ready", DOC))).hasStatus(200);
        assertThat(due()).isTrue();
    }

    @Test
    void documentsOnlyInstall() {
        VideoServiceTestSettings.clear(settings, actor);

        assertThat(send(DocumentsTestSettings.WEBHOOK_SECRET, "document.ready", body("document.ready", DOC))).hasStatus(200);
        assertThat(due()).isTrue();
    }

    @Test
    void badSignature401() {
        assertThat(send("whsec_other_DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDD", "document.ready", body("document.ready", DOC))).hasStatus(401);
        assertThat(due()).isFalse();
    }

    @Test
    void unknownDocument200() {
        String other = "doc_01JB5M2T4V6W8X0Y1Z3A5B7C9D";
        assertThat(send(DocumentsTestSettings.WEBHOOK_SECRET, "document.ready", body("document.ready", other))).hasStatus(200);
        assertThat(due()).isFalse();
    }

    @Test
    void bodyStatusIsIgnored() {
        assertThat(send(DocumentsTestSettings.WEBHOOK_SECRET, "document.failed", body("document.failed", DOC))).hasStatus(200);
        assertThat(status()).isEqualTo("PROCESSING");
        assertThat(due()).isTrue();
        verify(media, never()).onVideoServiceWebhook(any(), any(), any());
    }

    @Test
    void videoEventsUnchanged() {
        String video = "vid_01JB5K6A8B9C0D1E2F3G4H5J6K";
        String json = "{\"event\":\"video.ready\",\"rev\":1,\"video\":{\"id\":\"%s\"}}".formatted(video);

        assertThat(send(FakeVideoService.WEBHOOK_SECRET, "video.ready", json)).hasStatus(200);

        verify(media).onVideoServiceWebhook(org.mockito.ArgumentMatchers.eq(video), org.mockito.ArgumentMatchers.eq("video.ready"), isNull());
        assertThat(due()).isFalse();
    }
}
