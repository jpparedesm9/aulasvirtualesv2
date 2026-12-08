package cloud.aulasvirtuales.lms.scorm.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.scorm.internal.ContentTokens;
import cloud.aulasvirtuales.lms.scorm.internal.ScormProperties;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Class: DevContentControllerTest
 *
 * The backend's copy of the content Worker ({@code /api/dev/scorm/**}), active with {@code app.scorm.backend-delivery}
 * (on in dev and test): the same token and path checks, the same headers and, only here (R10), no
 * {@code X-Frame-Options} and the signed origin's {@code frame-ancestors}.
 */
@Import(ScormFixtures.MemoryStorage.class)
class DevContentControllerTest extends AbstractIntegrationTest {

    static final String ACME = "https://acme.aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired InMemoryObjectStorage storage;
    @Autowired ScormProperties props;

    UUID tenant;
    UUID pkg;
    UUID ana;

    @BeforeEach
    void seedPackage() {
        tenant = UUID.randomUUID();
        pkg = UUID.randomUUID();
        ana = UUID.randomUUID();
        put("m1/index.html", "<!doctype html><p>hola</p>");
        put("js/app.js", "console.log(1)");
        put("a b.html", "espacio");
        put("m\u00F3dulo/caf\u00E9.html", "nfc");
    }

    private void put(String path, String body) {
        storage.put("t/" + tenant + "/scorm/" + pkg + "/" + path, "application/octet-stream", body.getBytes(StandardCharsets.UTF_8));
    }

    private String token(UUID user, String origin, long exp) {
        return ContentTokens.sign(props.signingKey(), tenant, pkg, user, origin, exp);
    }

    private String token() {
        return token(ana, ACME, Instant.now().plusSeconds(3600).getEpochSecond());
    }

    private MvcTestResult get(String rawPath) {
        return mvc.get().uri(URI.create(rawPath)).exchange();
    }

    private MvcTestResult file(String token, String rawPath) {
        return get("/api/dev/scorm/p/" + token + "/" + rawPath);
    }

    private static void assertCommonHeaders(MvcTestResult r) {
        assertThat(r.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(r.getResponse().getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(r).headers().doesNotContainHeader("X-Frame-Options");
        assertThat(r).headers().doesNotContainHeader("Set-Cookie");
    }

    @Test
    void servesPackageFilesWithTheSameChecks() {
        String t = token();
        var page = file(t, "m1/index.html");
        assertThat(page).hasStatusOk();
        assertThat(page).bodyText().isEqualTo("<!doctype html><p>hola</p>");
        assertThat(page.getResponse().getHeader("Content-Type")).isEqualTo("text/html");   // no charset: the package's <meta> decides
        assertThat(page.getResponse().getHeader("Cache-Control")).isEqualTo("private, max-age=3600");
        assertThat(page.getResponse().getHeader("Content-Security-Policy")).isEqualTo("frame-ancestors 'self' " + ACME);
        assertCommonHeaders(page);
        assertThat(file(t, "js/app.js").getResponse().getHeader("Content-Type")).isEqualTo("text/javascript");

        // The path is decoded once, strictly (R15), and normalized to NFC like the .zip paths.
        assertThat(file(t, "a%20b.html")).bodyText().isEqualTo("espacio");
        assertThat(file(t, "mo%CC%81dulo/cafe%CC%81.html")).bodyText().isEqualTo("nfc");

        // 403: foreign signature, expired, another person with Ana's signature, another origin with the same signature.
        String[] p = t.split("\\.");
        String otherPerson = String.join(".", p[0], p[1], p[2], UUID.randomUUID().toString(), p[4], p[5], p[6]);
        String otherOrigin = String.join(".", p[0], p[1], p[2], p[3], "aHR0cHM6Ly9ldmlsLmV4YW1wbGU", p[5], p[6]);
        String expired = token(ana, ACME, Instant.now().minusSeconds(1).getEpochSecond());
        String forged = ContentTokens.sign("otra-clave", tenant, pkg, ana, ACME, Instant.now().plusSeconds(3600).getEpochSecond());
        for (String bad : new String[] {otherPerson, otherOrigin, expired, forged}) {
            assertThat(file(bad, "m1/index.html")).as(bad).hasStatus(403);
        }

        // 404: folder, invalid %XX (incomplete UTF-8) or nonexistent file.
        for (String path : new String[] {"m1/", "a%C3.html", "m1/nada.html"}) {
            assertThat(file(t, path)).as(path).hasStatus(404);
        }
        assertThat(get("/api/dev/scorm/p/" + t)).hasStatus(404);
        // "..", "//", %2F, %5C and %00 (also %25) do not pass the Spring Security firewall (400) and, if they did, the path
        // check would reject them (404): they never reach the storage.
        var claims = new ContentTokens.Claims(tenant, pkg, ana, ACME, 1);
        for (String path : new String[] {"../x.html", "%2e%2e/x.html", "..%2Fx.html", "m1//index.html", "a%5Cb.html", "a%00.html"}) {
            assertThat(file(t, path).getResponse().getStatus()).as(path).isIn(400, 404);
            assertThat(DevContentController.objectKey(claims, path)).as(path).isNull();
        }
        assertThat(DevContentController.objectKey(claims, "m1/index.html")).isEqualTo("t/" + tenant + "/scorm/" + pkg + "/m1/index.html");

        // 400: malformed token.
        assertThat(file(t.toUpperCase(), "m1/index.html")).hasStatus(400);
        assertThat(file("v1.abc", "m1/index.html")).hasStatus(400);
    }

    @Test
    void servesThePlayer() throws IOException {
        String expected;
        try (InputStream in = getClass().getResourceAsStream("/scorm/player.html")) {
            assertThat(in).as("scorm/player.html (pnpm build:player)").isNotNull();
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        var r = get("/api/dev/scorm/player/" + token());
        assertThat(r).hasStatusOk();
        assertThat(r).bodyText().isEqualTo(expected);
        assertThat(r.getResponse().getHeader("Content-Type")).isEqualToIgnoringCase("text/html; charset=utf-8");
        assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(r.getResponse().getHeader("Content-Security-Policy")).isEqualTo("frame-ancestors " + ACME);
        assertCommonHeaders(r);

        assertThat(get("/api/dev/scorm/player/" + token(ana, ACME, Instant.now().minusSeconds(1).getEpochSecond()))).hasStatus(403);
        assertThat(get("/api/dev/scorm/player/v1.abc")).hasStatus(400);
        assertThat(get("/api/dev/scorm/player/" + token() + "/x")).hasStatus(404);
    }

    @Test
    void framingIsOnlyLoosenedOnTheDevRoute() {
        var elsewhere = get("/api/tenant/courses");
        assertThat(elsewhere.getResponse().getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(get("/api/dev/scorm/player/v1.abc").getResponse().getHeader("X-Frame-Options")).isNull();
        // HEAD also works without a session (like the Worker), with no body; a junk Bearer does not break it.
        var head = mvc.head().uri(URI.create("/api/dev/scorm/p/" + token() + "/m1/index.html")).exchange();
        assertThat(head).hasStatusOk();
        assertThat(head).bodyText().isEmpty();
        assertThat(head.getResponse().getHeader("Content-Security-Policy")).isEqualTo("frame-ancestors 'self' " + ACME);
        assertThat(mvc.get().uri(URI.create("/api/dev/scorm/player/" + token())).header("Authorization", "Bearer basura").exchange())
                .hasStatusOk();
        // No session, but only GET and HEAD: a POST still requires authentication.
        assertThat(mvc.post().uri(URI.create("/api/dev/scorm/player/" + token())).exchange()).hasStatus(401);
    }

    @Test
    void routeExistsOnlyWithBackendDelivery() {
        ConditionalOnProperty condition = DevContentController.class.getAnnotation(ConditionalOnProperty.class);
        assertThat(condition).isNotNull();
        assertThat(condition.name()).containsExactly("app.scorm.backend-delivery");
        assertThat(condition.havingValue()).isEqualTo("true");
        assertThat(DevContentController.class.getAnnotation(Profile.class)).isNull();
    }

    private MvcTestResult fileOnHost(String host, String forwardedHost) {
        var request = mvc.get().uri(URI.create("/api/dev/scorm/p/" + token() + "/m1/index.html")).header("Host", host);
        if (forwardedHost != null) request = request.header("X-Forwarded-Host", forwardedHost);
        return request.exchange();
    }

    /** A platform host the tenancy filter lets through, so the request reaches the controller; not the content host (localhost). */
    static final String OTHER_HOST = "aulasvirtuales.cloud";

    @Test
    void aRequestForAnotherHostIs404() {
        boolean[] read = {false};
        storage.onNextRead(() -> read[0] = true);

        assertThat(fileOnHost(OTHER_HOST, null)).hasStatus(404);
        assertThat(mvc.get().uri(URI.create("/api/dev/scorm/player/" + token())).header("Host", OTHER_HOST).exchange())
                .hasStatus(404);
        assertThat(read[0]).isFalse();
        storage.onNextRead(null);
    }

    @Test
    void hostCheckIgnoresPortAndCase() {
        assertThat(fileOnHost("LOCALHOST:8080", null)).hasStatusOk();
    }

    @Test
    void forwardedHostIsNotTrusted() {
        assertThat(fileOnHost(OTHER_HOST, "localhost")).hasStatus(404);
    }
}
