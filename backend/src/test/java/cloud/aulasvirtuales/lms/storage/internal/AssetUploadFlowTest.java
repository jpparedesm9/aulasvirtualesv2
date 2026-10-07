package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class AssetUploadFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired ObjectStorage storage;

    TestFixtures.ProvisionedTenant t;
    String admin;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void seed() throws Exception {
        t = fixtures.provision("ast");
        admin = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), t.adminPassword())).exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    private MvcTestResult requestUpload(String contentType, long size, String visibility) {
        return mvc.post().uri("/api/tenant/assets/uploads").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"filename\":\"logo.png\",\"contentType\":\"%s\",\"sizeBytes\":%d,\"visibility\":\"%s\"}"
                        .formatted(contentType, size, visibility)).exchange();
    }

    private int put(String url, String contentType, byte[] body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    void presignedUploadCompleteAndDownload() throws Exception {
        byte[] bytes = "fake-png-bytes".getBytes();
        MvcTestResult ticket = requestUpload("image/png", bytes.length, "PUBLIC");
        assertThat(ticket).hasStatus(201);
        String id = JsonPath.read(ticket.getResponse().getContentAsString(), "$.assetId");
        String uploadUrl = JsonPath.read(ticket.getResponse().getContentAsString(), "$.uploadUrl");

        assertThat(put(uploadUrl, "image/png", bytes)).isEqualTo(200);

        MvcTestResult done = mvc.post().uri("/api/tenant/assets/" + id + "/complete").header("Host", t.host())
                .header("Authorization", "Bearer " + admin).exchange();
        assertThat(done).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("READY");
        String url = JsonPath.read(done.getResponse().getContentAsString(), "$.url");
        assertThat(url).contains("/aulas-test/t/" + t.tenantId() + "/");

        assertThat(mvc.get().uri("/api/tenant/assets/" + id + "/url").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatusOk();
    }

    @Test
    void privateAssetGetsPresignedGetUrlThatServesBytes() throws Exception {
        byte[] bytes = "private-doc".getBytes();
        MvcTestResult ticket = requestUpload("image/png", bytes.length, "PRIVATE");
        String id = JsonPath.read(ticket.getResponse().getContentAsString(), "$.assetId");
        put(JsonPath.read(ticket.getResponse().getContentAsString(), "$.uploadUrl"), "image/png", bytes);
        mvc.post().uri("/api/tenant/assets/" + id + "/complete").header("Host", t.host()).header("Authorization", "Bearer " + admin).exchange();

        String url = JsonPath.read(mvc.get().uri("/api/tenant/assets/" + id + "/url").header("Host", t.host())
                .header("Authorization", "Bearer " + admin).exchange().getResponse().getContentAsString(), "$.url");
        assertThat(url).contains("X-Amz-Signature");
        HttpResponse<byte[]> got = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(got.statusCode()).isEqualTo(200);
        assertThat(got.body()).isEqualTo(bytes);
    }

    @Test
    void completeRejectsSizeMismatchAndRemovesObject() throws Exception {
        // Review Focus 5: declara 10 bytes, sube 5000
        MvcTestResult ticket = requestUpload("image/png", 10, "PUBLIC");
        String id = JsonPath.read(ticket.getResponse().getContentAsString(), "$.assetId");
        String uploadUrl = JsonPath.read(ticket.getResponse().getContentAsString(), "$.uploadUrl");
        put(uploadUrl, "image/png", new byte[5000]);

        assertThat(mvc.post().uri("/api/tenant/assets/" + id + "/complete").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(storage.head("t/" + t.tenantId() + "/" + java.time.Year.now() + "/" + id)).isEmpty();
        assertThat(mvc.get().uri("/api/tenant/assets/" + id + "/url").header("Host", t.host()).header("Authorization", "Bearer " + admin))
                .hasStatus(409);
    }

    @Test
    void rejectsDisallowedTypeAndOversize() {
        assertThat(requestUpload("application/x-msdownload", 10, "PUBLIC")).hasStatus(422);
        assertThat(requestUpload("image/png", 50L * 1024 * 1024, "PUBLIC")).hasStatus(422);
    }
}
