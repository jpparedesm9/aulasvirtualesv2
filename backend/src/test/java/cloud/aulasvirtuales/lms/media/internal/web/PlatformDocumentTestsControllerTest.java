package cloud.aulasvirtuales.lms.media.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.internal.documents.DocumentCollector;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.DocumentsTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

class PlatformDocumentTestsControllerTest extends AbstractIntegrationTest {

    static final String BASE = "/api/platform/documents/tests";
    static final String HOST = "aulasvirtuales.cloud";

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired InMemoryObjectStorage storage;
    @Autowired DocumentCollector collector;
    @Autowired ProblemAdvice problems;
    @Autowired TestFixtures fixtures;

    final FakeVideoService fake = FakeVideoService.get();
    String root;
    UUID rootId;
    JdbcTemplate jdbc;

    @BeforeEach
    void login() throws Exception {
        fake.reset();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM media_document_job");
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = BunnyTestSettings.rootId(dataSource);
        DocumentsTestSettings.configure(settings, rootId, fake.baseUrl());
    }

    @AfterEach
    void clear() {
        DocumentsTestSettings.clear(settings, rootId);
    }

    MvcTestResult upload(byte[] content, String ocr) {
        var request = mvc.post().uri(BASE).header("Host", HOST).header("Authorization", "Bearer " + root).multipart()
                .file(new MockMultipartFile("file", "apuntes.pdf", "application/pdf", content));
        if (ocr != null) request = request.param("ocr", ocr);
        return request.exchange();
    }

    MvcTestResult get(String uri) { return mvc.get().uri(uri).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult delete(String id) {
        return mvc.delete().uri(BASE + "/" + id).header("Host", HOST).header("Authorization", "Bearer " + root).exchange();
    }

    static String json(MvcTestResult r, String path) throws Exception {
        return JsonPath.read(r.getResponse().getContentAsString(StandardCharsets.UTF_8), path).toString();
    }

    String newTest() throws Exception {
        var r = upload(new byte[] {1, 2, 3}, null);
        assertThat(r).hasStatus(201);
        return json(r, "$.id");
    }

    String remoteId(String id) {
        return jdbc.queryForObject("SELECT remote_id FROM media_document_job WHERE id = ?", String.class, UUID.fromString(id));
    }

    void collect() {
        jdbc.update("UPDATE media_document_job SET next_check_at = now() WHERE status = 'PROCESSING'");
        collector.tick();
    }

    @Test
    void uploadAndList() throws Exception {
        var r = upload(new byte[] {1, 2, 3}, "false");

        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.status").isEqualTo("PROCESSING");
        assertThat(r).bodyJson().extractingPath("$.ocr").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.filename").isEqualTo("apuntes.pdf");
        assertThat(r).bodyJson().extractingPath("$.durationMs").isNull();
        var list = get(BASE);
        assertThat(list).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(true);
        assertThat(list).bodyJson().extractingPath("$.defaultOcr").isEqualTo(true);
        assertThat(list).bodyJson().extractingPath("$.items[0].id").isEqualTo(json(r, "$.id"));
        assertThat(jdbc.queryForObject("SELECT reference FROM media_document_job", String.class)).isEqualTo("platform-test");
    }

    @Test
    void notConfigured() {
        DocumentsTestSettings.clear(settings, rootId);

        assertThat(get(BASE)).hasStatusOk().bodyJson().extractingPath("$.configured").isEqualTo(false);
        assertThat(upload(new byte[] {1}, null)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("DOCUMENTS_NOT_CONFIGURED");
    }

    @Test
    void detailOfReady() throws Exception {
        String id = newTest();
        // a two-byte character straddles the 200 KB mark
        String markdown = "a".repeat(204_799) + "ñ".repeat(60_000);
        Map<String, byte[]> images = new LinkedHashMap<>();
        images.put("images/extracted/" + "a".repeat(64) + ".png", new byte[] {1});
        images.put("images/extracted/" + "b".repeat(64) + ".png", new byte[] {2});
        fake.setDocument(remoteId(id), "ready", 3, "{\"pages\":[1]}", markdown, images);
        collect();

        var r = get(BASE + "/" + id);

        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.summary.status").isEqualTo("READY");
        assertThat(r).bodyJson().extractingPath("$.summary.pages").isEqualTo(3);
        assertThat(r).bodyJson().extractingPath("$.summary.imageCount").isEqualTo(2);
        assertThat(r).bodyJson().extractingPath("$.summary.durationMs").asNumber().isNotNull();
        String preview = json(r, "$.markdownPreview");
        assertThat(preview).isEqualTo("a".repeat(204_799));
        assertThat(preview.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(204_800);
        assertThat(r).bodyJson().extractingPath("$.markdownTruncated").isEqualTo(true);
        assertThat(r).bodyJson().extractingPath("$.jsonPreview").isEqualTo("{\"pages\":[1]}");
        assertThat(r).bodyJson().extractingPath("$.jsonTruncated").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.images.length()").isEqualTo(2);
        assertThat(r).bodyJson().extractingPath("$.images[0].name").isEqualTo("a".repeat(64) + ".png");
        assertThat(r).bodyJson().extractingPath("$.images[0].url").asString().contains("/prv/");
        assertThat(r).bodyJson().extractingPath("$.markdownUrl").asString().contains("/prv/").contains("document.md");
        assertThat(r).bodyJson().extractingPath("$.jsonUrl").asString().contains("/prv/").contains("document.json");
        assertThat(r).bodyJson().extractingPath("$.warnings[0]").isEqualTo("OCR_SKIPPED: pages 1");
    }

    @Test
    void detailOfFailed() throws Exception {
        String id = newTest();
        fake.failDocument(remoteId(id), "ENCRYPTED", "the PDF is encrypted");
        collect();

        var r = get(BASE + "/" + id);

        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.summary.status").isEqualTo("FAILED");
        assertThat(r).bodyJson().extractingPath("$.summary.errorCode").isEqualTo("ENCRYPTED");
        assertThat(r).bodyJson().extractingPath("$.summary.errorMessage").isEqualTo("the PDF is encrypted");
        assertThat(r).bodyJson().extractingPath("$.markdownPreview").isNull();
        assertThat(r).bodyJson().extractingPath("$.jsonPreview").isNull();
        assertThat(r).bodyJson().extractingPath("$.markdownUrl").isNull();
        assertThat(r).bodyJson().extractingPath("$.images.length()").isEqualTo(0);
    }

    @Test
    void deleteRemovesFilesAndRow() throws Exception {
        String id = newTest();
        fake.setDocument(remoteId(id), "ready", 1, "{}", "# a", Map.of());
        collect();
        String prefix = "platform/prv/documents/" + id + "/";
        assertThat(storage.listKeys(prefix)).isNotEmpty();

        assertThat(delete(id)).hasStatus(204);

        assertThat(storage.listKeys(prefix)).isEmpty();
        assertThat(get(BASE + "/" + id)).hasStatus(404);
        assertThat(delete(id)).hasStatus(404);
    }

    @Test
    void deleteWhileProcessingCancelsRemote() throws Exception {
        String id = newTest();
        String remote = remoteId(id);

        assertThat(delete(id)).hasStatus(204);

        assertThat(fake.documentDeleted(remote)).isTrue();
        assertThat(fake.requests()).anySatisfy(q -> {
            assertThat(q.method()).isEqualTo("DELETE");
            assertThat(q.query()).isEqualTo("deleteFiles=true");
        });

        String other = newTest();
        fake.failWith("DELETE", "/v1/documents/*", 500, "INTERNAL");
        assertThat(delete(other)).hasStatus(204);
        assertThat(get(BASE + "/" + other)).hasStatus(404);
    }

    @Test
    void tooLarge() {
        var r = upload(new byte[10 * 1024 * 1024 + 1], null);

        assertThat(r).hasStatus(413).bodyJson().extractingPath("$.code").isEqualTo("DOCUMENT_FILE_TOO_LARGE");
        assertThat(fake.documentCreateBodies()).isEmpty();
    }

    @Test
    void aMultipartAboveTheSpringLimitIsADocumentsError() throws Exception {
        // MockMvc does not go through the multipart resolver: the handler that receives its exception is tested
        var response = problems.handleException(new MaxUploadSizeExceededException(10L * 1024 * 1024),
                new ServletWebRequest(new MockHttpServletRequest("POST", BASE)));

        assertThat(response.getStatusCode().value()).isEqualTo(413);
        assertThat(((ProblemDetail) response.getBody()).getProperties()).containsEntry("code", "DOCUMENT_FILE_TOO_LARGE");
    }

    @Test
    void requiresPlatformAdmin() {
        assertThat(mvc.get().uri(BASE).header("Host", HOST)).hasStatus(401);
        TestFixtures.ProvisionedTenant t = fixtures.provision("doctst");
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(admin, BASE)).hasStatus(403);
    }
}
