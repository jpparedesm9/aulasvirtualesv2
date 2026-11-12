package cloud.aulasvirtuales.lms.auth.internal.sso.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.auth.internal.sso.SsoAccountResolver;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig;
import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig.Signup;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.VerifiedIdentity;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.TestFixtures.ProvisionedTenant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Ver y quitar los vínculos con Google y Microsoft: el administrador (users:manage) y cada persona con su propia cuenta. */
class ExternalIdentitiesControllerTest extends AbstractIntegrationTest {

    private static final TenantSignInConfig ANYONE = new TenantSignInConfig("google", true, 1, Signup.ANYONE, List.of());

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired SsoAccountResolver resolver;

    ProvisionedTenant t;
    TenantApi api;
    String admin;
    String maria;
    String mariaToken;
    String other;
    String otherToken;

    @BeforeEach
    void setUp() {
        t = fixtures.provision("sso-ident");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        maria = api.createUser(admin, "maria");
        other = api.createUser(admin, "otra");
        mariaToken = api.login("maria", "ClaveUser123");
        otherToken = api.login("otra", "ClaveUser123");
    }

    private void signIn(String provider, String subject, String username) {
        resolver.resolve(t.tenantId(), new VerifiedIdentity(provider, subject, username + "@" + t.host().split("\\.")[0] + ".test", false, null, "Persona"), ANYONE);
    }

    @Test
    void adminListsLinksWithoutExposingSubject() {
        signIn("google", "g-secret-subject", "maria");
        signIn("microsoft", "tid:oid-secret", "maria");

        var r = api.get(admin, "/api/tenant/users/" + maria + "/identities");

        assertThat(r).hasStatusOk();
        String body = TenantApi.body(r);
        assertThat(body).doesNotContain("secret").doesNotContain("subject");
        assertThat(r).bodyJson().extractingPath("$[*].provider").asArray().containsExactlyInAnyOrder("google", "microsoft");
        assertThat(r).bodyJson().extractingPath("$[0].emailAtLink").isEqualTo("maria@" + t.host().split("\\.")[0] + ".test");
        assertThat(r).bodyJson().extractingPath("$[0].linkedAt").isNotNull();
        assertThat(r).bodyJson().extractingPath("$[0].lastUsedAt").isNotNull();
    }

    @Test
    void adminRemovesALink() {
        signIn("google", "g-1", "maria");

        assertThat(api.delete(admin, "/api/tenant/users/" + maria + "/identities/google")).hasStatus(204);

        assertThat(api.get(admin, "/api/tenant/users/" + maria + "/identities")).hasStatusOk().bodyJson().extractingPath("$").asArray().isEmpty();
    }

    @Test
    void personListsAndRemovesOwnLinks() {
        signIn("google", "g-2", "maria");

        assertThat(api.get(mariaToken, "/api/auth/me/identities")).hasStatusOk().bodyJson().extractingPath("$[0].provider").isEqualTo("google");
        assertThat(api.delete(mariaToken, "/api/auth/me/identities/google")).hasStatus(204);
        assertThat(api.get(mariaToken, "/api/auth/me/identities")).hasStatusOk().bodyJson().extractingPath("$").asArray().isEmpty();
    }

    @Test
    void personWithoutManageCannotTouchAnotherAccount() {
        signIn("google", "g-3", "maria");

        assertThat(api.get(otherToken, "/api/tenant/users/" + maria + "/identities")).hasStatus(403);
        assertThat(api.delete(otherToken, "/api/tenant/users/" + maria + "/identities/google")).hasStatus(403);
        assertThat(api.get(admin, "/api/tenant/users/" + maria + "/identities")).hasStatusOk().bodyJson().extractingPath("$").asArray().hasSize(1);
    }

    @Test
    void removingMissingLinkIs404() {
        assertThat(api.delete(admin, "/api/tenant/users/" + maria + "/identities/google")).hasStatus(404);
        assertThat(api.delete(mariaToken, "/api/auth/me/identities/microsoft")).hasStatus(404);
        assertThat(api.delete(admin, "/api/tenant/users/" + UUID.randomUUID() + "/identities/google")).hasStatus(404);
        assertThat(api.delete(admin, "/api/tenant/users/" + maria + "/identities/yahoo")).hasStatus(404);
    }

    @Test
    void afterRemovingTheNextSignInLinksAgainByEmail() {
        signIn("google", "g-old", "maria");
        assertThat(api.delete(mariaToken, "/api/auth/me/identities/google")).hasStatus(204);

        // la misma persona vuelve (incluso con otra identidad de Google): se vincula otra vez por el correo
        signIn("google", "g-new", "maria");

        var r = api.get(admin, "/api/tenant/users/" + maria + "/identities");
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$").asArray().hasSize(1);
        assertThat(r).bodyJson().extractingPath("$[0].provider").isEqualTo("google");
    }
}
