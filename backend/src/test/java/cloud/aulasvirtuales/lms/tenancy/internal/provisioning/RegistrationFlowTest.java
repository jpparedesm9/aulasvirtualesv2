package cloud.aulasvirtuales.lms.tenancy.internal.provisioning;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class RegistrationFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TenantRepository tenants;
    @Autowired UserAccounts accounts;
    @Autowired Permissions permissions;
    @Autowired RecordingEmailSender mails;

    @BeforeEach void reset() { mails.clear(); }

    private String body(String slug, String customDomain) {
        return """
            {"institutionName":"Colegio %s","slug":"%s","customDomain":%s,
             "adminEmail":"rector@%s.test","adminPassword":"RectorClave123","adminDisplayName":"Rector","locale":"es"}
            """.formatted(slug, slug, customDomain == null ? "null" : "\"" + customDomain + "\"", slug);
    }

    @Test
    void registersInstitutionWithSubdomainAdminRolesAndWelcomeMail() {
        String slug = "reg-" + System.nanoTime() % 1_000_000;
        var result = mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)).exchange();
        assertThat(result).hasStatus(201).bodyJson()
                .extractingPath("$.loginUrl").isEqualTo("https://" + slug + ".aulasvirtuales.cloud");
        assertThat(result).bodyJson().extractingPath("$.customDomain").isNull();

        UUID tenantId = tenants.findBySlug(slug).orElseThrow().getId();
        TenantContext.runAs(tenantId, () -> {
            var admin = accounts.findByLogin("rector@" + slug + ".test").orElseThrow();
            assertThat(permissions.has(admin.id(), Capabilities.USERS_MANAGE)).isTrue();
        });
        assertThat(mails.sent()).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo("rector@" + slug + ".test");
            assertThat(m.body()).contains("https://" + slug + ".aulasvirtuales.cloud");
        });
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", slug + ".aulasvirtuales.cloud"))
                .hasStatusOk().bodyJson().extractingPath("$.slug").isEqualTo(slug);
    }

    @Test
    void customDomainReturnsDnsInstructionsAndStaysPending() {
        String slug = "dom-" + System.nanoTime() % 1_000_000;
        var result = mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, "Aulas." + slug + ".edu")).exchange();
        assertThat(result).hasStatus(201).bodyJson()
                .extractingPath("$.customDomain.hostname").isEqualTo("aulas." + slug + ".edu");
        assertThat(result).bodyJson().extractingPath("$.customDomain.status").isEqualTo("PENDING");
        assertThat(result).bodyJson().extractingPath("$.customDomain.txtRecordName").isEqualTo("_aulasvirtuales-verify.aulas." + slug + ".edu");
        assertThat(result).bodyJson().extractingPath("$.customDomain.txtRecordValue").asString().startsWith("av-verify=");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", "aulas." + slug + ".edu")).hasStatus(404);
    }

    @Test
    void duplicateSlugIs409AndInvalidSlugIs422() {
        String slug = "dup-" + System.nanoTime() % 1_000_000;
        mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)).exchange();
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)))
                .hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("SLUG_TAKEN");
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body("www", null)))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("SLUG_INVALID");
        assertThat(mvc.get().uri("/api/public/slugs/" + slug + "/availability").header("Host", "aulasvirtuales.cloud"))
                .hasStatusOk().bodyJson().extractingPath("$.available").isEqualTo(false);
    }

    @Test
    void registrationIsOnlyAvailableOnPlatformHost() {
        String slug = "host-" + System.nanoTime() % 1_000_000;
        mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)).exchange();
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", slug + ".aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body("otro-" + slug, null)))
                .hasStatus(404);
    }

    @Test
    void failedInitializerRollsBackTenant() {
        // contraseña sin dígito → incumple la política por defecto → identity falla → el tenant no debe quedar creado
        String slug = "rb-" + System.nanoTime() % 1_000_000;
        String bad = body(slug, null).replace("RectorClave123", "sinnumeros");
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(bad)).hasStatus(422);
        assertThat(tenants.findBySlug(slug)).isEmpty();
    }
}
