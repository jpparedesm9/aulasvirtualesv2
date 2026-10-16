package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.FeedTokens;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Gestión del enlace de suscripción: crear, rotar, consultar sin revelar el token y desactivar. */
class CalendarFeedFlowTest extends AbstractIntegrationTest {
    static final String URI = "/api/tenant/calendar/feed";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    TestFixtures.ProvisionedTenant t; TenantApi api; String admin, student;

    @BeforeEach
    void seed() {
        t = fixtures.provision("feed");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        api.createUser(admin, "alumna");
        student = api.login("alumna", "ClaveUser123");
    }

    @AfterEach
    void cleanUp() {
        if (t != null) superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try { work.accept(new JdbcTemplate(ds)); } finally { ds.destroy(); }
    }

    private List<Map<String, Object>> rows() {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        superuser(j -> out.addAll(j.queryForList("SELECT * FROM calendar_feed WHERE tenant_id = ?", t.tenantId())));
        return out;
    }

    private String token(String url) {
        String prefix = "https://" + t.host() + "/api/public/calendar/feed/";
        return url.substring(prefix.length(), url.length() - ".ics".length());
    }

    @Test
    void createsTheLinkAndReturnsItOnlyOnce() {
        var r = api.post(student, URI, "");
        assertThat(r).hasStatus(201);
        assertThat(r).headers().hasValue("Cache-Control", "no-store");
        String url = TenantApi.json(r, "$.url");
        assertThat(url).startsWith("https://" + t.host() + "/api/public/calendar/feed/").endsWith(".ics");
        assertThat(TenantApi.<String>json(r, "$.webcalUrl")).isEqualTo("webcal://" + url.substring("https://".length()));
        assertThat(TenantApi.<Object>json(r, "$.createdAt")).isNotNull();
        String token = token(url);
        assertThat(FeedTokens.wellFormed(token)).isTrue();

        var status = api.get(student, URI);
        assertThat(status).hasStatusOk();
        assertThat(status).headers().hasValue("Cache-Control", "no-store");
        assertThat(TenantApi.<Boolean>json(status, "$.active")).isTrue();
        assertThat(TenantApi.<Object>json(status, "$.createdAt")).isNotNull();
        assertThat(TenantApi.<Object>json(status, "$.lastUsedAt")).isNull();
        assertThat(status).bodyText().doesNotContain(token);

        var rows = rows();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("token_hash")).isEqualTo(FeedTokens.hash(token));
        assertThat(rows.get(0).values().stream().map(String::valueOf)).noneMatch(v -> v.contains(token));
    }

    @Test
    void generatingAgainRotatesTheLink() {
        String first = token(TenantApi.json(api.post(student, URI, ""), "$.url"));
        String second = token(TenantApi.json(api.post(student, URI, ""), "$.url"));
        assertThat(second).isNotEqualTo(first);
        var rows = rows();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("token_hash")).isEqualTo(FeedTokens.hash(second)).isNotEqualTo(FeedTokens.hash(first));
    }

    @Test
    void eachUserHasTheirOwnLink() {
        api.post(student, URI, "");
        api.post(admin, URI, "");
        assertThat(rows()).hasSize(2);
        assertThat(api.delete(student, URI)).hasStatus(204);
        assertThat(TenantApi.<Boolean>json(api.get(admin, URI), "$.active")).isTrue();
        assertThat(rows()).hasSize(1);
    }

    @Test
    void statusWithoutLinkIsInactiveWithNulls() {
        var r = api.get(student, URI);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(r, "$.active")).isFalse();
        assertThat(TenantApi.<Object>json(r, "$.createdAt")).isNull();
        assertThat(TenantApi.<Object>json(r, "$.lastUsedAt")).isNull();
    }

    @Test
    void deactivatingIsIdempotent() {
        api.post(student, URI, "");
        assertThat(api.delete(student, URI)).hasStatus(204);
        assertThat(TenantApi.<Boolean>json(api.get(student, URI), "$.active")).isFalse();
        assertThat(api.delete(student, URI)).hasStatus(204);
        assertThat(rows()).isEmpty();
    }

    @Test
    void requiresAuthentication() {
        assertThat(mvc.post().uri(URI).header("Host", t.host())).hasStatus(401);
        assertThat(mvc.get().uri(URI).header("Host", t.host())).hasStatus(401);
        assertThat(mvc.delete().uri(URI).header("Host", t.host())).hasStatus(401);
    }

    /** R11: la cuenta de plataforma no es un usuario de la institución; su token en el host de plataforma no entra al enlace. */
    @Test
    void aPlatformAccountCannotManageTheLink() {
        String host = "aulasvirtuales.cloud";
        String root = TenantApi.json(mvc.post().uri("/api/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange(), "$.accessToken");
        assertThat(mvc.post().uri(URI).header("Host", host).header("Authorization", "Bearer " + root)).hasStatus(403);
        assertThat(mvc.get().uri(URI).header("Host", host).header("Authorization", "Bearer " + root)).hasStatus(403);
        assertThat(mvc.delete().uri(URI).header("Host", host).header("Authorization", "Bearer " + root)).hasStatus(403);
        assertThat(rows()).isEmpty();
    }
}
