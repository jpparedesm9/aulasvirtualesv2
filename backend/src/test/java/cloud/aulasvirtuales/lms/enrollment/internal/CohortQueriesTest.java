package cloud.aulasvirtuales.lms.enrollment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.enrollment.CohortRef;
import cloud.aulasvirtuales.lms.enrollment.Cohorts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Interfaz pública Cohorts: consultas JDBC sobre cohort y cohort_member acotadas por la RLS. */
class CohortQueriesTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Cohorts cohorts;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;
    UUID u1, u2, u3;
    UUID beta, alfa, gamma;

    @BeforeEach
    void seed() {
        t = fixtures.provision("coq");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        u1 = UUID.fromString(api.createUser(admin, "cq1"));
        u2 = UUID.fromString(api.createUser(admin, "cq2"));
        u3 = UUID.fromString(api.createUser(admin, "cq3"));
        // creadas fuera de orden alfabético para comprobar el orden por nombre
        beta = cohort("Beta");
        alfa = cohort("Alfa");
        gamma = cohort("Gamma");
        members(beta, u1, u2);
        members(alfa, u2);
        members(gamma, u3);
    }

    private UUID cohort(String name) {
        return UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"%s\"}".formatted(name)), "$.id"));
    }

    private void members(UUID cohort, UUID... users) {
        String ids = String.join(",", java.util.Arrays.stream(users).map(u -> "\"" + u + "\"").toList());
        assertThat(api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[" + ids + "]}")).hasStatusOk();
    }

    private <T> T asTenant(java.util.function.Supplier<T> body) { return TenantContext.runAs(t.tenantId(), body); }

    @Test
    void allListsTheInstitutionCohortsByName() {
        assertThat(asTenant(cohorts::all)).extracting(CohortRef::name).containsExactly("Alfa", "Beta", "Gamma");
    }

    @Test
    void findReturnsTheCohortButNotOneFromAnotherInstitution() {
        assertThat(asTenant(() -> cohorts.find(beta))).contains(new CohortRef(beta, "Beta"));
        assertThat(asTenant(() -> cohorts.find(UUID.randomUUID()))).isEmpty();

        var other = fixtures.provision("coq2");
        assertThat(TenantContext.runAs(other.tenantId(), () -> cohorts.find(beta))).isEmpty();
        assertThat(TenantContext.runAs(other.tenantId(), cohorts::all)).isEmpty();
    }

    @Test
    void withAnyMemberReturnsOnlyTheCohortsOfThoseUsersByName() {
        assertThat(asTenant(() -> cohorts.withAnyMember(List.of(u1)))).extracting(CohortRef::name).containsExactly("Beta");
        assertThat(asTenant(() -> cohorts.withAnyMember(List.of(u1, u2)))).extracting(CohortRef::name).containsExactly("Alfa", "Beta");
        assertThat(asTenant(() -> cohorts.withAnyMember(List.of(u1, u3)))).extracting(CohortRef::name).containsExactly("Beta", "Gamma");
        assertThat(asTenant(() -> cohorts.withAnyMember(List.of(UUID.randomUUID())))).isEmpty();
        assertThat(asTenant(() -> cohorts.withAnyMember(List.of()))).isEmpty();
    }

    @Test
    void cohortIdsOfListsTheCohortsOfTheUser() {
        assertThat(asTenant(() -> cohorts.cohortIdsOf(u1))).isEqualTo(Set.of(beta));
        assertThat(asTenant(() -> cohorts.cohortIdsOf(u2))).isEqualTo(Set.of(alfa, beta));
        assertThat(asTenant(() -> cohorts.cohortIdsOf(UUID.randomUUID()))).isEmpty();
    }

    @Test
    void memberIdsListsTheMembersOfTheCohort() {
        assertThat(asTenant(() -> cohorts.memberIds(beta))).containsExactlyInAnyOrder(u1, u2);
        assertThat(asTenant(() -> cohorts.memberIds(gamma))).containsExactly(u3);
        assertThat(asTenant(() -> cohorts.memberIds(UUID.randomUUID()))).isEmpty();
    }

    @Test
    void namesResolvesSeveralCohortsAndIgnoresUnknownOnes() {
        assertThat(asTenant(() -> cohorts.names(List.of(beta, alfa, UUID.randomUUID()))))
                .containsOnly(java.util.Map.entry(beta, "Beta"), java.util.Map.entry(alfa, "Alfa"));
    }
}
