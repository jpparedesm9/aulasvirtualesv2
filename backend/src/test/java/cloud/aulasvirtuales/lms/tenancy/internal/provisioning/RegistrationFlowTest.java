package cloud.aulasvirtuales.lms.tenancy.internal.provisioning;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FailingTenantInitializer;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

class RegistrationFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TenantRepository tenants;
    @Autowired TenantDomainRepository domains;
    @Autowired TransactionTemplate tx;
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
    void weakAdminPasswordIsRejectedBeforeAnythingIsWritten() {
        // contraseña sin dígito → incumple la política por defecto → identity.validate falla antes de crear nada
        String slug = "rb-" + System.nanoTime() % 1_000_000;
        String bad = body(slug, null).replace("RectorClave123", "sinnumeros");
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(bad))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("PASSWORD_POLICY");
        assertThat(tenants.findBySlug(slug)).isEmpty();
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", slug + ".aulasvirtuales.cloud")).hasStatus(404);
    }

    @Test
    void failureInLaterInitializerRollsBackTenantAfterIdentityAndAccessCommitted() {
        String slug = "rbc-" + System.nanoTime() % 1_000_000;
        FailingTenantInitializer.FAIL.set(true);
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)))
                .hasStatus(500);
        // identity y access ya habían confirmado su trabajo: el borrado en cascada debe dejar el tenant sin rastro
        assertThat(tenants.findBySlug(slug)).isEmpty();
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", slug + ".aulasvirtuales.cloud")).hasStatus(404);
        // y el slug vuelve a estar disponible
        FailingTenantInitializer.FAIL.set(false);
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null))).hasStatus(201);
    }

    @AfterEach void resetFailing() { FailingTenantInitializer.FAIL.set(false); }

    @Test
    void concurrentRegistrationsOfTheSameSlugYieldExactlyOneCreated() throws Exception {
        String slug = "race-" + System.nanoTime() % 1_000_000;
        int n = 4;
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                            .contentType(MediaType.APPLICATION_JSON).content(body(slug, null)).exchange()
                            .getResponse().getStatus();
                }));
            }
            ready.await();
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : futures) statuses.add(f.get(60, TimeUnit.SECONDS));
            assertThat(statuses).filteredOn(st -> st == 201).hasSize(1);
            assertThat(statuses).filteredOn(st -> st == 409).hasSize(n - 1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void welcomeMailFailureDoesNotBreakRegistration() {
        String slug = "mail-" + System.nanoTime() % 1_000_000;
        mails.failing(true);
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, null))).hasStatus(201);
        assertThat(tenants.findBySlug(slug).orElseThrow().getStatus()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", slug + ".aulasvirtuales.cloud")).hasStatusOk();
    }

    @ParameterizedTest
    @ValueSource(strings = {"evil.com/path", "a..b.edu", "10.0.0.1", "under_score.edu", "nodots", "x.aulasvirtuales.cloud", "aulasvirtuales.cloud"})
    void invalidCustomDomainsAre422(String domain) {
        String slug = "bad-" + System.nanoTime() % 1_000_000;
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, domain)))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_INVALID");
        assertThat(tenants.findBySlug(slug)).isEmpty();
    }

    @Test
    void unverifiedCustomDomainClaimDoesNotReserveTheHostname() throws Exception {
        String slug = "cd1-" + System.nanoTime() % 1_000_000;
        String domain = "aulas." + slug + ".edu";
        var first = mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, domain)).exchange();
        assertThat(first).hasStatus(201);
        // el reclamo sin verificar de otra institución no bloquea a quien registra el mismo dominio: recibe su propio token
        var second = mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body("cd2-" + slug, domain)).exchange();
        assertThat(second).hasStatus(201).bodyJson().extractingPath("$.customDomain.status").isEqualTo("PENDING");
        String firstToken = JsonPath.read(first.getResponse().getContentAsString(), "$.customDomain.txtRecordValue");
        String secondToken = JsonPath.read(second.getResponse().getContentAsString(), "$.customDomain.txtRecordValue");
        assertThat(secondToken).startsWith("av-verify=").isNotEqualTo(firstToken);
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", domain)).hasStatus(404);
    }

    @Test
    void customDomainVerifiedByAnotherInstitutionIs409() {
        String slug = "cd3-" + System.nanoTime() % 1_000_000;
        String domain = "aulas." + slug + ".edu";
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body(slug, domain))).hasStatus(201);
        UUID tenantId = tenants.findBySlug(slug).orElseThrow().getId();
        tx.executeWithoutResult(s -> domains.findByTenantIdOrderByCreatedAt(tenantId).stream()
                .filter(d -> d.getHostname().equals(domain)).forEach(TenantDomain::markVerified));
        assertThat(mvc.post().uri("/api/public/registrations").header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON).content(body("cd4-" + slug, domain)))
                .hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_TAKEN");
    }
}
