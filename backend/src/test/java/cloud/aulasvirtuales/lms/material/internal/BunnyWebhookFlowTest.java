package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.web.TrustedProxyResolver;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Webhook público de Bunny (spec §5): HMAC del cuerpo exacto, sin contexto de institución, y solo como aviso para releer por API. */
@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
@ExtendWith(OutputCaptureExtension.class)
class BunnyWebhookFlowTest extends VideoFlowSupport {

    static final String URI = "/api/webhooks/bunny-stream";
    static final String API_HOST = "api.aulasvirtuales.cloud";

    @Autowired ApplicationEvents events;
    @Autowired Environment env;

    /**
     * Source of the client addresses: the rate limiter keeps ONE counter per route and IP for the whole JVM (300 a minute for this webhook), so
     * a shared address makes a test fail with 429 as soon as the suite has posted enough requests in the same minute, whatever the test does.
     * Every request gets an address of its own.
     */
    static final AtomicInteger IPS = new AtomicInteger();

    static String nextIp() {
        int n = IPS.incrementAndGet();
        return "10.99." + (n / 250 % 250) + "." + (n % 250 + 1);
    }

    static String body(String library, String guid, int status) {
        return "{\"VideoLibraryId\":" + library + ",\"VideoGuid\":\"" + guid + "\",\"Status\":" + status + "}";
    }

    /** HMAC-SHA256 propio del test (no el de la implementación). */
    static String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(FakeBunny.READONLY_KEY.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    MvcTestResult post(String host, String body, String signature, String version, String algorithm) {
        var req = mvc.post().uri(URI).header("Host", host).contentType(MediaType.APPLICATION_JSON).content(body.getBytes(StandardCharsets.UTF_8))
                .header(TrustedProxyResolver.TOKEN_HEADER, env.getRequiredProperty("app.proxy.token")).header("X-Forwarded-For", nextIp());
        if (signature != null) req = req.header("X-BunnyStream-Signature", signature);
        if (version != null) req = req.header("X-BunnyStream-Signature-Version", version);
        if (algorithm != null) req = req.header("X-BunnyStream-Signature-Algorithm", algorithm);
        return req.exchange();
    }

    MvcTestResult notice(String guid, int status) {
        String b = body(FakeBunny.LIBRARY_ID, guid, status);
        return post(API_HOST, b, sign(b), "v1", "hmac-sha256");
    }

    long readyEvents() { return events.stream(VideoStatusChanged.class).filter(e -> e.status().name().equals("READY")).count(); }

    @Test
    void aSignedNoticeMakesTheServerReadTheRealStateFromTheApi() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 90, 1_234);                     // la API dice «Finished»
        assertThat(notice(guid, 3)).hasStatusOk();               // el webhook dice 3: se ignora el cuerpo
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(notice(guid, 5)).hasStatusOk();               // un cuerpo con «Error» no degrada nada: la API sigue diciendo 4
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(bunny.count("GET", "/videos/" + guid)).isEqualTo(1);   // READY: el segundo aviso ni siquiera relee (M-1)
    }

    /**
     * M-1: un aviso solo relee por API si el vídeo no está READY y no se releyó hace menos de 10 s (avisos repetidos o reenviados no
     * multiplican las llamadas a Bunny). Un vídeo aún CREATED (recién creado) sí se relee.
     */
    @Test
    void noticesForReadyOrJustReadVideosDoNotCallBunnyAgain() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 3, 0, 0);
        assertThat(notice(guid, 3)).hasStatusOk();               // aún CREATED: se relee
        assertThat(videoStatusOf(item)).isEqualTo("PROCESSING");
        assertThat(bunny.count("GET", "/videos/" + guid)).isEqualTo(1);
        for (int i = 0; i < 3; i++) assertThat(notice(guid, 3)).hasStatusOk();
        assertThat(bunny.count("GET", "/videos/" + guid)).isEqualTo(1);   // releído hace < 10 s

        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET updated_at = now() - interval '11 seconds' WHERE external_id = ?", guid));
        bunny.setStatus(guid, 4, 90, 1_234);
        assertThat(notice(guid, 4)).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(bunny.count("GET", "/videos/" + guid)).isEqualTo(2);

        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET updated_at = now() - interval '1 hour' WHERE external_id = ?", guid));
        assertThat(notice(guid, 4)).hasStatusOk();
        assertThat(bunny.count("GET", "/videos/" + guid)).isEqualTo(2);   // READY: no se relee
    }

    @Test
    void reachableOnTheApiHostWithoutATenantOrAToken() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String b = body(FakeBunny.LIBRARY_ID, guidOf(item), 3);
        assertThat(post(API_HOST, b, sign(b), "v1", "hmac-sha256")).hasStatusOk();          // no 404 TENANT_NOT_FOUND
        assertThat(post("aulasvirtuales.cloud", b, sign(b), "v1", "hmac-sha256")).hasStatusOk();
        assertThat(mvc.post().uri(URI).header("Host", API_HOST).header("Authorization", "Bearer basura").contentType(MediaType.APPLICATION_JSON)
                .content(b).header("X-BunnyStream-Signature", sign(b)).header("X-BunnyStream-Signature-Version", "v1")
                .header("X-BunnyStream-Signature-Algorithm", "hmac-sha256")).hasStatusOk();
        // Solo POST a esa ruta exacta es público: el resto de /api/webhooks sigue exigiendo autenticación
        assertThat(mvc.get().uri(URI).header("Host", API_HOST)).hasStatus(401);
        assertThat(mvc.post().uri("/api/webhooks/otra").header("Host", API_HOST).contentType(MediaType.APPLICATION_JSON).content(b)
                .header("X-BunnyStream-Signature", sign(b)).header("X-BunnyStream-Signature-Version", "v1")
                .header("X-BunnyStream-Signature-Algorithm", "hmac-sha256")).hasStatus(401);
    }

    @Test
    void rejectsBadSignaturesReserializedBodiesAndOtherAlgorithms() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String b = body(FakeBunny.LIBRARY_ID, guidOf(item), 3);
        String spaced = b.replace(":", ": ").replace(",", ", ");
        assertThat(post(API_HOST, b, "00" + sign(b).substring(2), "v1", "hmac-sha256")).hasStatus(401);
        assertThat(post(API_HOST, spaced, sign(b), "v1", "hmac-sha256")).hasStatus(401);
        assertThat(post(API_HOST, b, sign(b), "v2", "hmac-sha256")).hasStatus(401);
        assertThat(post(API_HOST, b, sign(b), "v1", "hmac-sha1")).hasStatus(401);
        assertThat(post(API_HOST, b, null, null, null)).hasStatus(401);
        settings.clear(rootId, SettingKeys.BUNNY_READONLY_KEY);
        assertThat(post(API_HOST, b, sign(b), "v1", "hmac-sha256")).hasStatus(401);
        assertThat(bunny.count("GET", "/videos")).isZero();
    }

    @Test
    void aRejectionRevealsNothingAboutTheVideo() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String known = body(FakeBunny.LIBRARY_ID, guidOf(item), 3);
        String unknown = body(FakeBunny.LIBRARY_ID, UUID.randomUUID().toString(), 3);
        MvcTestResult a = post(API_HOST, known, tampered(sign(known)), "v1", "hmac-sha256");
        MvcTestResult b = post(API_HOST, unknown, tampered(sign(unknown)), "v1", "hmac-sha256");
        assertThat(a).hasStatus(401);
        assertThat(b).hasStatus(401);
        assertThat(TenantApi.body(a)).isEqualTo(TenantApi.body(b)).doesNotContain(guidOf(item));
    }

    @Test
    void anOversizedBodyIsRejectedEvenIfCorrectlySigned() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 90, 1_234);
        String big = "{\"VideoLibraryId\":12345,\"VideoGuid\":\"" + guid + "\",\"Status\":3,\"x\":\"" + "a".repeat(16 * 1024) + "\"}";
        assertThat(post(API_HOST, big, sign(big), "v1", "hmac-sha256")).hasStatus(401);
        assertThat(bunny.count("GET", "/videos")).isZero();
        assertThat(videoStatusOf(item)).isEqualTo("CREATED");
    }

    /** Como si el cuerpo llegara troceado (chunked): sin Content-Length, getContentLengthLong() == -1. */
    static RequestPostProcessor withoutContentLength() {
        return req -> {
            MockHttpServletRequest chunked = new MockHttpServletRequest(req.getServletContext(), req.getMethod(), req.getRequestURI()) {
                @Override public int getContentLength() { return -1; }
                @Override public long getContentLengthLong() { return -1; }
            };
            chunked.setServletPath(req.getServletPath());
            chunked.setPathInfo(req.getPathInfo());
            chunked.setContextPath(req.getContextPath());
            chunked.setServerName(req.getServerName());
            chunked.setContentType(req.getContentType());
            chunked.setContent(req.getContentAsByteArray());
            for (String name : java.util.Collections.list(req.getHeaderNames())) {
                if (name.equalsIgnoreCase("Content-Length")) continue;
                for (String v : java.util.Collections.list(req.getHeaders(name))) chunked.addHeader(name, v);
            }
            return chunked;
        };
    }

    @Test
    void anOversizedChunkedBodyIsRejectedByTheBoundedReadEvenIfSigned() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 90, 1_234);
        // JSON válido de exactamente 16 KB + 1 byte, firmado entero: solo lo para el tope de la lectura acotada
        String head = "{\"VideoLibraryId\":12345,\"VideoGuid\":\"" + guid + "\",\"Status\":3,\"x\":\"";
        String big = head + "a".repeat(16 * 1024 + 1 - head.length() - 2) + "\"}";
        assertThat(big.getBytes(StandardCharsets.UTF_8)).hasSize(16 * 1024 + 1);
        MvcTestResult r = mvc.post().uri(URI).header("Host", API_HOST).contentType(MediaType.APPLICATION_JSON)
                .content(big.getBytes(StandardCharsets.UTF_8)).header("X-BunnyStream-Signature", sign(big))
                .header("X-BunnyStream-Signature-Version", "v1").header("X-BunnyStream-Signature-Algorithm", "hmac-sha256")
                .with(withoutContentLength()).exchange();
        assertThat(r).hasStatus(401);
        assertThat(bunny.count("GET", "/videos")).isZero();
        assertThat(videoStatusOf(item)).isEqualTo("CREATED");
    }

    @Test
    void anUppercaseGuidStillFindsTheVideo() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 90, 1_234);
        assertThat(notice(guid.toUpperCase(java.util.Locale.ROOT), 3)).hasStatusOk();
        assertThat(videoStatusOf(item)).isEqualTo("READY");
    }

    @Test
    void aFailedReadDoesNotLogTheFullGuid(CapturedOutput output) {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.failWith("GET", "/videos/", 500);
        assertThat(notice(guid, 3)).hasStatusOk();
        assertThat(output.getOut()).contains("No se pudo leer el vídeo").contains(guid.substring(guid.length() - 8)).doesNotContain(guid);
        assertThat(videoStatusOf(item)).isEqualTo("CREATED");
    }

    @Test
    void duplicateAndOutOfOrderNoticesAreIdempotent() {
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String guid = guidOf(item);
        bunny.setStatus(guid, 4, 90, 1_234);
        for (int i = 0; i < 3; i++) assertThat(notice(guid, 3)).hasStatusOk();
        assertThat(notice(guid, 1)).hasStatusOk();              // aviso viejo («Uploaded») que llega tarde
        assertThat(videoStatusOf(item)).isEqualTo("READY");
        assertThat(readyEvents()).isEqualTo(1);
    }

    @Test
    void unknownVideosAndOtherLibrariesAreAcknowledgedWithoutCallingBunny() {
        assertThat(notice(UUID.randomUUID().toString(), 3)).hasStatusOk();
        String item = videoItem(section("Vídeos"), "clase.mp4", 10);
        String b = body("99999", guidOf(item), 3);
        assertThat(post(API_HOST, b, sign(b), "v1", "hmac-sha256")).hasStatusOk();
        String junk = "{\"VideoLibraryId\":12345,\"VideoGuid\":\"../../x\",\"Status\":3}";
        assertThat(post(API_HOST, junk, sign(junk), "v1", "hmac-sha256")).hasStatusOk();
        String notJson = "esto no es json";
        assertThat(post(API_HOST, notJson, sign(notJson), "v1", "hmac-sha256")).hasStatusOk();
        assertThat(bunny.count("GET", "/videos")).isZero();
        assertThat(videoStatusOf(item)).isEqualTo("CREATED");
    }

    /** Firma con el primer carácter SIEMPRE distinto del válido (sustituirlo por un valor fijo coincidía 1 de cada 16 veces). */
    private static String tampered(String signature) {
        return (signature.charAt(0) == '0' ? '1' : '0') + signature.substring(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aNoticeOnlyTouchesTheInstitutionThatOwnsTheVideo() {
        String mine = videoItem(section("Vídeos"), "mio.mp4", 10);
        TestFixtures.ProvisionedTenant other = fixtures.provision("whk");
        setVideoProvider(other.tenantId(), MediaProvider.BUNNY);   // sin el permiso su vídeo iría a S3 (ADR-0028)
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        String otherCourse = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses", "{\"shortName\":\"WHK\",\"fullName\":\"Otro\"}"), "$.id");
        String otherSection = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"S\"}"), "$.id");
        String otherItem = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"suyo.mp4\",\"sizeBytes\":10,\"contentType\":\"video/mp4\"}".formatted(otherSection)), "$.itemId");
        String otherGuid = ((List<Object>) TenantApi.json(otherApi.get(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material"),
                "$.sections[*].items[?(@.id=='" + otherItem + "')].video.externalId")).get(0).toString();

        bunny.setStatus(otherGuid, 4, 10, 100);
        assertThat(notice(otherGuid, 3)).hasStatusOk();
        assertThat(videoStatusOf(mine)).isEqualTo("CREATED");
        assertThat(((List<Object>) TenantApi.json(otherApi.get(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material"),
                "$.sections[*].items[?(@.id=='" + otherItem + "')].video.status")).get(0)).isEqualTo("READY");
    }
}
