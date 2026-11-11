package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.enrollment.internal.EnrollmentJobs;
import cloud.aulasvirtuales.lms.enrollment.internal.MembershipEnrollmentSync;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MembershipEnrollmentTest extends MembershipTestSupport {

    @Autowired EnrollmentJobs jobs;
    @Autowired MembershipEnrollmentSync sync;

    @BeforeEach
    void freeOffer() {
        community();
        offers.upsert(t.tenantId(), true, 0, "Comunidad", null);
    }

    private String member(String username) {
        api.createUser(admin, username);
        return api.login(username, "ClaveUser123");
    }

    private UUID idOf(String token) { return UUID.fromString(TenantApi.json(api.get(token, "/api/auth/me"), "$.id")); }

    private List<String> myCourses(String token) { return TenantApi.json(api.get(token, "/api/tenant/me/courses"), "$[*].course.id"); }

    private long membershipEnrollments(UUID userId, String status) {
        return superuserCount("""
                SELECT count(*) FROM enrollment e JOIN enrol_method m ON m.id = e.method_id
                 WHERE m.type = 'MEMBERSHIP' AND e.user_id = '%s' AND e.status = '%s'""".formatted(userId, status));
    }

    @Test
    void anActiveMemberIsEnrolledAsStudentInEveryVisibleCourseIncludingNewAndNewlyVisibleOnes() {
        String a = course("MEM-A", true);
        String hidden = course("MEM-B", false);
        String token = member("socio1");
        assertThat(api.post(token, "/api/tenant/membership/join", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(myCourses(token)).containsExactly(a);
        String later = course("MEM-C", true);
        assertThat(myCourses(token)).containsExactlyInAnyOrder(a, later);
        api.patch(admin, "/api/tenant/courses/" + hidden, "{\"visible\":true}");
        assertThat(myCourses(token)).containsExactlyInAnyOrder(a, later, hidden);
        String participants = TenantApi.body(api.get(admin, "/api/tenant/courses/" + a + "/participants"));
        assertThat(participants).contains("\"methodType\":\"MEMBERSHIP\"").contains("\"roleCode\":\"student\"");
    }

    @Test
    void endingTheMembershipSuspendsTheEnrollmentsKeepingThemAndRejoiningRestoresThem() {
        String a = course("MEM-D", true);
        String token = member("socio2");
        api.post(token, "/api/tenant/membership/join", "{}");
        UUID userId = idOf(token);
        lifecycle.cancelByMember(t.tenantId(), userId, null);   // gratuita: vence al instante
        assertThat(myCourses(token)).isEmpty();
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(1);
        assertThat(api.post(token, "/api/tenant/membership/join", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(myCourses(token)).containsExactly(a);
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);   // la misma matrícula, reactivada
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isZero();
    }

    /** Una membresía gratuita no tiene periodo pagado por delante: cancelarla vence al instante (sin PayPal) y suspende sus matrículas. */
    @Test
    void cancellingAFreeMembershipExpiresItImmediatelyAndSuspendsItsEnrollments() {
        course("MEM-F", true);
        course("MEM-G", true);
        String token = member("socio5");
        api.post(token, "/api/tenant/membership/join", "{}");
        UUID userId = idOf(token);
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(2);
        var cancelled = lifecycle.cancelByMember(t.tenantId(), userId, null);
        assertThat(cancelled.status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(cancelled.source()).isEqualTo(MemberSource.FREE);
        assertThat(memberSubs.openOf(t.tenantId(), userId)).isEmpty();
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(2);
        assertThat(membershipEnrollments(userId, "ACTIVE")).isZero();
        assertThat(myCourses(token)).isEmpty();
        assertThat(cloud.aulasvirtuales.lms.support.FakePayPal.get().count("POST", "/v1/billing/subscriptions")).isZero();
        assertThat(notices("membership.expired")).isEqualTo(1);
        assertThat(api.post(token, "/api/tenant/membership/me/cancel", "{}").getResponse().getStatus()).isEqualTo(404);   // ya no hay abierta
    }

    @Test
    void membershipEnrollmentsAndTheMethodAreProtectedFromManualChanges() {
        String a = course("MEM-E", true);
        String token = member("socio3");
        api.post(token, "/api/tenant/membership/join", "{}");
        List<String> ids = TenantApi.json(api.get(admin, "/api/tenant/courses/" + a + "/participants"), "$.content[?(@.methodType == 'MEMBERSHIP')].enrollmentId");
        String enrollment = ids.get(0);
        assertThat(api.patch(admin, "/api/tenant/courses/" + a + "/enrollments/" + enrollment, "{\"suspended\":true}").getResponse().getStatus()).isEqualTo(409);
        assertThat(api.delete(admin, "/api/tenant/courses/" + a + "/enrollments/" + enrollment).getResponse().getStatus()).isEqualTo(409);
        List<String> methods = TenantApi.json(api.get(admin, "/api/tenant/courses/" + a + "/enrol-methods"), "$[?(@.type == 'MEMBERSHIP')].id");
        assertThat(api.delete(admin, "/api/tenant/courses/" + a + "/enrol-methods/" + methods.get(0)).getResponse().getStatus()).isEqualTo(409);
        assertThat(api.patch(admin, "/api/tenant/courses/" + a + "/enrol-methods/" + methods.get(0), "{\"enabled\":false}").getResponse().getStatus()).isEqualTo(409);
        assertThat(api.post(admin, "/api/tenant/courses/" + a + "/enrol-methods", "{\"type\":\"MEMBERSHIP\"}").getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void theRepairEnrolsMembersWhoseEventWasLostAndSuspendsFormerMembers() {
        String a = course("MEM-F", true);
        String token = member("socio4");
        UUID userId = idOf(token);
        UUID row = memberRow(userId, SubscriptionStatus.ACTIVE, MemberSource.FREE, 0);   // sin evento
        assertThat(myCourses(token)).isEmpty();
        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(true));
        assertThat(myCourses(token)).containsExactly(a);
        superuser("UPDATE member_subscription SET status = 'EXPIRED' WHERE id = '" + row + "'");   // tampoco hay evento
        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(true));
        assertThat(myCourses(token)).isEmpty();
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(1);
    }

    @Test
    void aManualEnrollmentOfTheSameUserIsUntouched() {
        String a = course("MEM-G", true);
        String token = member("socio5");
        UUID userId = idOf(token);
        assertThat(api.post(admin, "/api/tenant/courses/" + a + "/enrollments", "{\"userIds\":[\"" + userId + "\"]}").getResponse().getStatus()).isEqualTo(201);
        api.post(token, "/api/tenant/membership/join", "{}");
        lifecycle.cancelByMember(t.tenantId(), userId, null);
        assertThat(myCourses(token)).containsExactly(a);   // la matrícula manual sigue dando acceso
    }

    @Test
    void theRepairIsIdempotentAndAHiddenCourseKeepsItsMembershipEnrollments() {
        String a = course("MEM-H", true);
        String token = member("socio6");
        UUID userId = idOf(token);
        api.post(token, "/api/tenant/membership/join", "{}");
        assertThat(TenantContext.runAs(t.tenantId(), () -> sync.repair(t.tenantId()))).isZero();   // nada que corregir
        api.patch(admin, "/api/tenant/courses/" + a, "{\"visible\":false}");
        assertThat(TenantContext.runAs(t.tenantId(), () -> sync.repair(t.tenantId()))).isZero();
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);   // ocultar el curso no desmatricula (R7)
    }

    @Test
    void aStaleActiveDecisionCannotReactivateAMemberWhoExpiredBeforeTheBatchRan() {
        course("MEM-I", true);
        String token = member("socio7");
        UUID userId = idOf(token);
        api.post(token, "/api/tenant/membership/join", "{}");
        lifecycle.cancelByMember(t.tenantId(), userId, null);   // vence: sus matrículas quedan SUSPENDED
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(1);
        // el oyente de un alta anterior decidió «activo» y su lote corre ahora, con el miembro ya vencido
        assertThat(TenantContext.runAs(t.tenantId(), () -> sync.enrolPass(t.tenantId(), userId))).isZero();
        // y el repaso con una foto vieja que aún lo incluye
        assertThat(TenantContext.runAs(t.tenantId(), () -> sync.repair(t.tenantId(), Set.of(userId)))).isZero();
        assertThat(membershipEnrollments(userId, "ACTIVE")).isZero();
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(1);
        assertThat(myCourses(token)).isEmpty();
    }

    @Test
    void aStaleInactiveDecisionCannotSuspendAMemberWhoJoinedBeforeTheBatchRan() {
        String a = course("MEM-J", true);
        String token = member("socio8");
        UUID userId = idOf(token);
        api.post(token, "/api/tenant/membership/join", "{}");
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);
        // el oyente de una baja anterior decidió «inactivo» y su lote corre ahora, con el miembro ya de vuelta
        assertThat(TenantContext.runAs(t.tenantId(), () -> sync.suspendPass(t.tenantId(), userId))).isZero();
        assertThat(TenantContext.runAs(t.tenantId(), () -> sync.repair(t.tenantId(), Set.of()))).isZero();
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);
        assertThat(myCourses(token)).containsExactly(a);
    }
}
