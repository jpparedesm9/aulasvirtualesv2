package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.storage.internal.repo.AssetRepository;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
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
    @Autowired AssetRepository assetRepo;

    TestFixtures.ProvisionedTenant t;
    String admin;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void seed() throws Exception {
        t = fixtures.provision("ast");
        admin = login(t, t.adminEmail(), t.adminPassword());
    }

    private String login(TestFixtures.ProvisionedTenant tenant, String login, String password) throws Exception {
        return JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", tenant.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange()
                .getResponse().getContentAsString(), "$.accessToken");
    }

    private MvcTestResult requestUpload(String token, String contentType, long size, String visibility) {
        return mvc.post().uri("/api/tenant/assets/uploads").header("Host", t.host()).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"filename\":\"logo.png\",\"contentType\":\"%s\",\"sizeBytes\":%d,\"visibility\":\"%s\"}"
                        .formatted(contentType, size, visibility)).exchange();
    }

    private MvcTestResult requestUpload(String contentType, long size, String visibility) {
        return requestUpload(admin, contentType, size, visibility);
    }

    private MvcTestResult complete(TestFixtures.ProvisionedTenant tenant, String token, String id) {
        return mvc.post().uri("/api/tenant/assets/" + id + "/complete").header("Host", tenant.host())
                .header("Authorization", "Bearer " + token).exchange();
    }

    private MvcTestResult complete(String id) { return complete(t, admin, id); }

    private MvcTestResult urlOf(TestFixtures.ProvisionedTenant tenant, String token, String id) {
        return mvc.get().uri("/api/tenant/assets/" + id + "/url").header("Host", tenant.host())
                .header("Authorization", "Bearer " + token).exchange();
    }

    private MvcTestResult urlOf(String id) { return urlOf(t, admin, id); }

    private static String assetId(MvcTestResult ticket) throws Exception { return JsonPath.read(ticket.getResponse().getContentAsString(), "$.assetId"); }

    private static String uploadUrl(MvcTestResult ticket) throws Exception { return JsonPath.read(ticket.getResponse().getContentAsString(), "$.uploadUrl"); }

    /** PUT con las cabeceras exactas que devolvió el ticket. */
    private int putWithTicketHeaders(MvcTestResult ticket, byte[] body) throws Exception {
        Map<String, String> headers = JsonPath.read(ticket.getResponse().getContentAsString(), "$.headers");
        var b = HttpRequest.newBuilder(URI.create(uploadUrl(ticket))).PUT(HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach(b::header);
        return http.send(b.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private int put(String url, String contentType, byte[] body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", contentType).header("If-None-Match", "*")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private HttpResponse<byte[]> get(String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private String storedKey(String assetId) {
        return TenantContext.runAs(t.tenantId(), () -> assetRepo.findById(UUID.fromString(assetId)).orElseThrow().getStorageKey());
    }

    @Test
    void presignedUploadCompleteAndDownload() throws Exception {
        byte[] bytes = "fake-png-bytes".getBytes();
        MvcTestResult ticket = requestUpload("image/png", bytes.length, "PUBLIC");
        assertThat(ticket).hasStatus(201);
        String id = assetId(ticket);
        Map<String, String> headers = JsonPath.read(ticket.getResponse().getContentAsString(), "$.headers");
        assertThat(headers).containsEntry("Content-Type", "image/png").containsEntry("If-None-Match", "*");

        assertThat(putWithTicketHeaders(ticket, bytes)).isEqualTo(200);

        MvcTestResult done = complete(id);
        assertThat(done).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("READY");
        String url = JsonPath.read(done.getResponse().getContentAsString(), "$.url");
        assertThat(url).contains("/aulas-test/t/" + t.tenantId() + "/pub/");
        assertThat(storedKey(id)).startsWith("t/" + t.tenantId() + "/pub/");

        assertThat(urlOf(id)).hasStatusOk().hasHeader("Cache-Control", "no-store");

        // lectura anónima de un objeto PUBLIC
        HttpResponse<byte[]> anon = get(url);
        assertThat(anon.statusCode()).isEqualTo(200);
        assertThat(anon.body()).isEqualTo(bytes);
    }

    @Test
    void privateAssetGetsPresignedGetUrlThatServesBytesAndIsNotAnonymouslyReadable() throws Exception {
        byte[] bytes = "private-doc".getBytes();
        MvcTestResult ticket = requestUpload("image/png", bytes.length, "PRIVATE");
        String id = assetId(ticket);
        assertThat(putWithTicketHeaders(ticket, bytes)).isEqualTo(200);
        assertThat(complete(id)).hasStatusOk().bodyJson().extractingPath("$.url").isNull();

        String key = storedKey(id);
        assertThat(key).startsWith("t/" + t.tenantId() + "/prv/");

        String url = JsonPath.read(urlOf(id).getResponse().getContentAsString(), "$.url");
        assertThat(url).contains("X-Amz-Signature");
        HttpResponse<byte[]> got = get(url);
        assertThat(got.statusCode()).isEqualTo(200);
        assertThat(got.body()).isEqualTo(bytes);

        // sin firma: el objeto privado no es legible por anónimos
        assertThat(get(storage.publicUrl(key)).statusCode()).isEqualTo(403);
    }

    @Test
    void oversizedPutIsRejectedByStorageAndCompleteFindsNoObject() throws Exception {
        // declara 10 bytes y sube 5000: el tamaño va firmado en el PUT
        MvcTestResult ticket = requestUpload("image/png", 10, "PUBLIC");
        String id = assetId(ticket);
        int status = putWithTicketHeaders(ticket, new byte[5000]);
        assertThat(status).isIn(400, 403);

        assertThat(complete(id)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(storage.head(storedKey(id))).isEmpty();
        assertThat(urlOf(id)).hasStatus(409);
    }

    @Test
    void undersizedPutIsRejectedByStorage() throws Exception {
        MvcTestResult ticket = requestUpload("image/png", 5000, "PUBLIC");
        String id = assetId(ticket);
        assertThat(putWithTicketHeaders(ticket, new byte[10])).isIn(400, 403);
        assertThat(complete(id)).hasStatus(422);
        assertThat(storage.head(storedKey(id))).isEmpty();
    }

    @Test
    void completeDeletesObjectWhenStoredSizeDiffersFromDeclared() throws Exception {
        // defensa en profundidad: objeto subido por otra vía (clave conocida) con tamaño distinto al declarado
        MvcTestResult ticket = requestUpload("image/png", 10, "PUBLIC");
        String id = assetId(ticket);
        String key = storedKey(id);
        String foreignUrl = storage.presignPut(key, "image/png", 5000, Duration.ofMinutes(1));
        assertThat(put(foreignUrl, "image/png", new byte[5000])).isEqualTo(200);

        assertThat(complete(id)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(storage.head(key)).isEmpty();
        assertThat(urlOf(id)).hasStatus(409);
    }

    @Test
    void readyAssetCannotBeOverwrittenWithTheSamePresignedUrl() throws Exception {
        byte[] original = "original-bytes".getBytes();
        MvcTestResult ticket = requestUpload("image/png", original.length, "PUBLIC");
        String id = assetId(ticket);
        assertThat(putWithTicketHeaders(ticket, original)).isEqualTo(200);
        assertThat(complete(id)).hasStatusOk();
        String key = storedKey(id);
        ObjectStorage.ObjectMeta before = storage.head(key).orElseThrow();

        byte[] tampered = "tampered-bytes".getBytes();   // misma longitud, distinto contenido
        assertThat(tampered.length).isEqualTo(original.length);
        assertThat(putWithTicketHeaders(ticket, tampered)).isIn(412, 403);

        assertThat(storage.head(key).orElseThrow().etag()).isEqualTo(before.etag());
        assertThat(get(storage.publicUrl(key)).body()).isEqualTo(original);
    }

    @Test
    void putWithDifferentContentTypeIsRejectedAndCompleteFails() throws Exception {
        byte[] bytes = "some-bytes".getBytes();
        MvcTestResult ticket = requestUpload("image/png", bytes.length, "PUBLIC");
        String id = assetId(ticket);
        var req = HttpRequest.newBuilder(URI.create(uploadUrl(ticket))).header("Content-Type", "image/jpeg")
                .header("If-None-Match", "*").PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
        assertThat(http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        assertThat(complete(id)).hasStatus(422);
    }

    @Test
    void completeBeforeUploadFailsAndRepeatedCompleteIsIdempotent() throws Exception {
        byte[] bytes = "abc-bytes".getBytes();
        MvcTestResult ticket = requestUpload("image/png", bytes.length, "PUBLIC");
        String id = assetId(ticket);
        assertThat(complete(id)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");

        assertThat(putWithTicketHeaders(ticket, bytes)).isEqualTo(200);
        assertThat(complete(id)).hasStatusOk();
        assertThat(complete(id)).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("READY");
    }

    @Test
    void otherTenantCannotCompleteOrReadAsset() throws Exception {
        byte[] bytes = "tenant-a".getBytes();
        MvcTestResult ticket = requestUpload("image/png", bytes.length, "PUBLIC");
        String id = assetId(ticket);
        assertThat(putWithTicketHeaders(ticket, bytes)).isEqualTo(200);
        assertThat(complete(id)).hasStatusOk();

        TestFixtures.ProvisionedTenant other = fixtures.provision("ast2");
        String otherAdmin = login(other, other.adminEmail(), other.adminPassword());
        assertThat(complete(other, otherAdmin, id)).hasStatus(404);
        assertThat(urlOf(other, otherAdmin, id)).hasStatus(404);
    }

    @Test
    void userWithoutUploadPermissionIsForbidden() throws Exception {
        var created = mvc.post().uri("/api/tenant/users").header("Host", t.host()).header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"plain\",\"email\":\"plain@%s.test\",\"displayName\":\"U\",\"password\":\"ClaveUser123\",\"locale\":\"en\"}"
                        .formatted(t.slug())).exchange();
        assertThat(created).hasStatus(201);
        String plain = login(t, "plain", "ClaveUser123");

        assertThat(requestUpload(plain, "image/png", 10, "PUBLIC")).hasStatus(403);
        assertThat(complete(t, plain, UUID.randomUUID().toString())).hasStatus(403);
    }

    @Test
    void rejectsDisallowedTypeAndOversize() {
        assertThat(requestUpload("application/x-msdownload", 10, "PUBLIC")).hasStatus(422);
        assertThat(requestUpload("image/png", 50L * 1024 * 1024, "PUBLIC")).hasStatus(422);
    }
}
