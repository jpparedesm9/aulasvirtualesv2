package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.StubDnsVerifier;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class DomainAdminFlowTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired StubDnsVerifier dns;

    TestFixtures.ProvisionedTenant a;
    TestFixtures.ProvisionedTenant b;
    String tokenA;
    String tokenB;

    @BeforeEach
    void seed() throws Exception {
        a = fixtures.provision("dom-a");
        b = fixtures.provision("dom-b");
        tokenA = token(a);
        tokenB = token(b);
    }

    private String token(TestFixtures.ProvisionedTenant t) throws Exception {
        String body = mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(t.adminEmail(), t.adminPassword())).exchange()
                .getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    private MvcTestResult addDomain(TestFixtures.ProvisionedTenant t, String token, String hostname) {
        return mvc.post().uri("/api/tenant/domains").header("Host", t.host()).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"hostname\":\"" + hostname + "\"}").exchange();
    }

    @Test
    void customDomainLifecycle() throws Exception {
        String custom = "campus-" + a.slug() + ".edu";
        MvcTestResult created = addDomain(a, tokenA, custom.toUpperCase());
        assertThat(created).hasStatus(201).bodyJson().extractingPath("$.verificationStatus").isEqualTo("PENDING");
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        String txtName = JsonPath.read(created.getResponse().getContentAsString(), "$.txtRecordName");
        String txtValue = JsonPath.read(created.getResponse().getContentAsString(), "$.txtRecordValue");
        assertThat(txtName).isEqualTo("_aulasvirtuales-verify." + custom);

        // sin registro TXT → 422 y sigue PENDING; TLS no permitido
        assertThat(mvc.post().uri("/api/tenant/domains/" + id + "/verify").header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_VERIFICATION_FAILED");
        assertThat(mvc.get().uri("/internal/tls/allow?domain=" + custom).header("Host", "10.0.0.1")).hasStatus(403);

        // con TXT correcto → VERIFIED, TLS permitido y el host resuelve
        dns.records.put(txtName, List.of("v=spf1 -all", txtValue));
        assertThat(mvc.post().uri("/api/tenant/domains/" + id + "/verify").header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatusOk().bodyJson().extractingPath("$.verificationStatus").isEqualTo("VERIFIED");
        assertThat(mvc.get().uri("/internal/tls/allow?domain=" + custom).header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", custom)).hasStatusOk()
                .bodyJson().extractingPath("$.slug").isEqualTo(a.slug());

        // primario → primaryHostname cambia
        assertThat(mvc.post().uri("/api/tenant/domains/" + id + "/primary").header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatusOk().bodyJson().extractingPath("$.primary").isEqualTo(true);
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", a.host())).bodyJson()
                .extractingPath("$.primaryHostname").isEqualTo(custom);

        // Review Focus 4: otro tenant no puede registrar el mismo dominio
        assertThat(addDomain(b, tokenB, custom)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_TAKEN");

        // no se puede quitar el dominio primario
        assertThat(mvc.delete().uri("/api/tenant/domains/" + id).header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatus(409);
    }

    @Test
    void unverifiedClaimOfAnotherTenantDoesNotReserveTheHostname() throws Exception {
        String custom = "squat-" + a.slug() + ".edu";
        String txtName = "_aulasvirtuales-verify." + custom;
        // A reclama un dominio que no controla: nunca podrá publicar su TXT
        String bodyA = addDomain(a, tokenA, custom).getResponse().getContentAsString();
        String idA = JsonPath.read(bodyA, "$.id");
        String txtA = JsonPath.read(bodyA, "$.txtRecordValue");

        // B, que sí controla el DNS, puede reclamarlo igualmente y recibe su propio token
        MvcTestResult createdB = addDomain(b, tokenB, custom);
        assertThat(createdB).hasStatus(201).bodyJson().extractingPath("$.verificationStatus").isEqualTo("PENDING");
        String idB = JsonPath.read(createdB.getResponse().getContentAsString(), "$.id");
        String txtB = JsonPath.read(createdB.getResponse().getContentAsString(), "$.txtRecordValue");
        assertThat(txtB).isNotEqualTo(txtA);
        // un mismo tenant no repite su reclamo
        assertThat(addDomain(a, tokenA, custom)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_TAKEN");
        // con dos reclamos pendientes el host ni resuelve ni obtiene TLS
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", custom)).hasStatus(404);
        assertThat(mvc.get().uri("/internal/tls/allow?domain=" + custom).header("Host", "10.0.0.1")).hasStatus(403);

        // B publica su TXT y verifica: el dominio es suyo
        dns.records.put(txtName, List.of(txtB));
        assertThat(post(b, tokenB, "/api/tenant/domains/" + idB + "/verify")).hasStatusOk()
                .bodyJson().extractingPath("$.verificationStatus").isEqualTo("VERIFIED");
        assertThat(mvc.get().uri("/internal/tls/allow?domain=" + custom).header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", custom)).hasStatusOk()
                .bodyJson().extractingPath("$.slug").isEqualTo(b.slug());

        // el reclamo de A no prospera: sin su TXT falla la verificación, y con él el hostname ya está verificado por B
        assertThat(post(a, tokenA, "/api/tenant/domains/" + idA + "/verify")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_VERIFICATION_FAILED");
        dns.records.put(txtName, List.of(txtB, txtA));
        assertThat(post(a, tokenA, "/api/tenant/domains/" + idA + "/verify")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_TAKEN");
        assertThat(mvc.get().uri("/api/public/tenant").header("Host", custom)).hasStatusOk()
                .bodyJson().extractingPath("$.slug").isEqualTo(b.slug());
    }

    @Test
    void wildcardSubdomainsAreAlwaysTlsAllowedAndUnknownAreNot() {
        assertThat(mvc.get().uri("/internal/tls/allow?domain=cualquiera.aulasvirtuales.cloud").header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/internal/tls/allow?domain=aulasvirtuales.cloud").header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/internal/tls/allow?domain=a.b.aulasvirtuales.cloud").header("Host", "10.0.0.1")).hasStatus(403);
        assertThat(mvc.get().uri("/internal/tls/allow?domain=evil.example.com").header("Host", "10.0.0.1")).hasStatus(403);
    }

    @Test
    void baseDomainCannotBeRegisteredAsCustom() {
        assertThat(addDomain(a, tokenA, "otro.aulasvirtuales.cloud")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_INVALID");
    }

    @Test
    void domainEndpointsRequireCapability() throws Exception {
        mvc.post().uri("/api/tenant/users").header("Host", a.host()).header("Authorization", "Bearer " + tokenA)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"plain\",\"email\":\"plain@" + a.slug() + ".test\",\"displayName\":\"Plain\",\"password\":\"ClavePlain123\",\"locale\":\"es\"}").exchange();
        String plainToken = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", a.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"plain\",\"password\":\"ClavePlain123\"}").exchange().getResponse().getContentAsString(), "$.accessToken");
        assertThat(mvc.get().uri("/api/tenant/domains").header("Host", a.host()).header("Authorization", "Bearer " + plainToken))
                .hasStatus(403).bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");
    }

    private MvcTestResult post(TestFixtures.ProvisionedTenant t, String token, String uri) {
        return mvc.post().uri(uri).header("Host", t.host()).header("Authorization", "Bearer " + token).exchange();
    }

    private String createDomain(TestFixtures.ProvisionedTenant t, String token, String hostname) throws Exception {
        return JsonPath.read(addDomain(t, token, hostname).getResponse().getContentAsString(), "$.id");
    }

    @Test
    void domainIdsOfAnotherTenantAreNotFound() throws Exception {
        String id = createDomain(a, tokenA, "iso-" + a.slug() + ".edu");
        assertThat(post(b, tokenB, "/api/tenant/domains/" + id + "/verify")).hasStatus(404);
        assertThat(post(b, tokenB, "/api/tenant/domains/" + id + "/primary")).hasStatus(404);
        assertThat(mvc.delete().uri("/api/tenant/domains/" + id).header("Host", b.host()).header("Authorization", "Bearer " + tokenB))
                .hasStatus(404);
        // y sigue existiendo para su dueño
        assertThat(mvc.get().uri("/api/tenant/domains").header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatusOk().bodyJson().extractingPath("$[*].id").asArray().contains(id);
    }

    @Test
    void settingPrimaryOnPendingDomainIsRejected() throws Exception {
        String id = createDomain(a, tokenA, "pend-" + a.slug() + ".edu");
        assertThat(post(a, tokenA, "/api/tenant/domains/" + id + "/primary")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_NOT_VERIFIED");
    }

    @Test
    void failedVerificationLeavesDomainPending() throws Exception {
        String custom = "fail-" + a.slug() + ".edu";
        String id = createDomain(a, tokenA, custom);
        assertThat(post(a, tokenA, "/api/tenant/domains/" + id + "/verify")).hasStatus(422);
        assertThat(mvc.get().uri("/api/tenant/domains").header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatusOk().bodyJson().extractingPath("$[?(@.id=='" + id + "')].verificationStatus").asArray().containsExactly("PENDING");
    }

    @Test
    void dnsInfrastructureFailureIsReportedAsVerificationFailure() throws Exception {
        String custom = "dnsdown-" + a.slug() + ".edu";
        String id = createDomain(a, tokenA, custom);
        dns.failing.add("_aulasvirtuales-verify." + custom);
        try {
            assertThat(post(a, tokenA, "/api/tenant/domains/" + id + "/verify")).hasStatus(422)
                    .bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_VERIFICATION_FAILED");
        } finally {
            dns.failing.clear();
        }
    }

    @Test
    void subdomainCannotBeRemovedEvenWhenNotPrimary() throws Exception {
        String custom = "keep-" + a.slug() + ".edu";
        String body = addDomain(a, tokenA, custom).getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.id");
        dns.records.put("_aulasvirtuales-verify." + custom, List.of((String) JsonPath.read(body, "$.txtRecordValue")));
        assertThat(post(a, tokenA, "/api/tenant/domains/" + id + "/verify")).hasStatusOk();
        assertThat(post(a, tokenA, "/api/tenant/domains/" + id + "/primary")).hasStatusOk();
        List<String> subIds = JsonPath.read(mvc.get().uri("/api/tenant/domains").header("Host", a.host()).header("Authorization", "Bearer " + tokenA)
                .exchange().getResponse().getContentAsString(), "$[?(@.kind=='SUBDOMAIN')].id");
        assertThat(mvc.delete().uri("/api/tenant/domains/" + subIds.get(0)).header("Host", a.host()).header("Authorization", "Bearer " + tokenA))
                .hasStatus(409);
    }

    @Test
    void invalidHostnamesAreRejectedAndNeverTlsAllowed() throws Exception {
        assertThat(addDomain(a, tokenA, "not_a_host")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("DOMAIN_INVALID");
        assertThat(mvc.get().uri("/internal/tls/allow?domain=-bad.aulasvirtuales.cloud").header("Host", "10.0.0.1")).hasStatus(403);
    }
}
