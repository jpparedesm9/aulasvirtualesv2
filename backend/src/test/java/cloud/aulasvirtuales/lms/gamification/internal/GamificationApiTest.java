package cloud.aulasvirtuales.lms.gamification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** API de insignias (spec §6, §9): las propias y la vista del docente; endpoints reales sobre el flujo real del foro. */
class GamificationApiTest extends GamificationTestSupport {

    private static final String ME = "/api/tenant/gamification/me/badges";

    private String students() { return "/api/tenant/courses/" + courseId + "/gamification/students"; }

    // ---------------------------------------------------------------- /me/badges

    @Test
    void meReturnsCatalogWithEarnedAndProgress() {
        for (int i = 0; i < 2; i++) topicOk(student, activity(inAMonth(), false), "A tiempo " + i);
        drain();

        var r = api.get(student, ME);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.items[*].code")).containsExactly("FIRST_PARTICIPATION", "ON_TIME_5", "ACCEPTED_ANSWER");
        assertThat(TenantApi.<Boolean>json(r, "$.items[0].earned")).isTrue();
        assertThat(TenantApi.<String>json(r, "$.items[0].awardedAt")).isNotNull();
        assertThat(TenantApi.<Object>json(r, "$.items[0].progress")).isNull();
        assertThat(TenantApi.<Boolean>json(r, "$.items[1].earned")).isFalse();
        assertThat(TenantApi.<Object>json(r, "$.items[1].awardedAt")).isNull();
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.current")).isEqualTo(2);
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.target")).isEqualTo(5);
        assertThat(TenantApi.<Boolean>json(r, "$.items[2].earned")).isFalse();
        assertThat(TenantApi.<Object>json(r, "$.items[2].progress")).isNull();
        assertThat(TenantApi.<Object>json(r, "$.items[2].awardedAt")).isNull();
    }

    @Test
    void meWithNothingEarnedStillListsCatalogWithZeroProgress() {
        var r = api.get(student2, ME);
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<Boolean>>json(r, "$.items[*].earned")).containsExactly(false, false, false);
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.current")).isZero();
    }

    @Test
    void meNeverReturnsOthersBadges() {
        topicOk(student, activity(inAMonth(), false), "Mío");
        drain();

        var other = api.get(student2, ME);
        assertThat(other).hasStatusOk();
        assertThat(TenantApi.<List<Boolean>>json(other, "$.items[*].earned")).containsExactly(false, false, false);
        assertThat(TenantApi.<Integer>json(other, "$.items[1].progress.current")).isZero();
        // un parámetro no puede cambiar de persona
        var tampered = api.get(student2, ME + "?userId=" + studentId);
        assertThat(TenantApi.<List<Boolean>>json(tampered, "$.items[*].earned")).containsExactly(false, false, false);
    }

    @Test
    void progressCapsAtTarget() {
        for (int i = 0; i < 6; i++) topicOk(student, activity(inAMonth(), false), "A tiempo " + i);
        drain();

        var r = api.get(student, ME);
        assertThat(TenantApi.<Boolean>json(r, "$.items[1].earned")).isTrue();
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.current")).isEqualTo(5);
        assertThat(TenantApi.<Integer>json(r, "$.items[1].progress.target")).isEqualTo(5);
    }

    // ---------------------------------------------------------------- vista del docente

    @Test
    void studentsViewRequiresModerateOrCourseUpdate() {
        assertThat(api.get(student, students())).hasStatus(403);
        assertThat(api.get(teacher, students())).hasStatusOk();
        assertThat(api.get(admin, students())).hasStatusOk();
    }

    @Test
    void studentsViewOfOtherTenantCourseIs404() {
        TestFixtures.ProvisionedTenant other = provision("gamifb");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, students())).hasStatus(404);
        assertThat(api.get(teacher, "/api/tenant/courses/" + UUID.randomUUID() + "/gamification/students")).hasStatus(404);
    }

    @Test
    void studentsViewListsOnlyEnrolledStudentsOfThatCourse() {
        topicOk(student, activity(inAMonth(), false), "Mío");
        // un alumno de otro curso con insignia no aparece
        UUID outsider = UUID.fromString(api.createUser(admin, "afuera"));
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"GAM2\",\"fullName\":\"Otro\"}"), "$.id");
        enrol(api, admin, otherCourse, outsider, "student");
        drain();

        var r = api.get(teacher, students());
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<List<String>>json(r, "$.items[*].userId")).containsExactlyInAnyOrder(studentId.toString(), student2Id.toString());
        assertThat(TenantApi.<List<String>>json(r, "$.items[?(@.userId=='" + studentId + "')].badges[*]")).containsExactly("FIRST_PARTICIPATION");
        assertThat(TenantApi.<List<Object>>json(r, "$.items[?(@.userId=='" + student2Id + "')].badges[*]")).isEmpty();
    }

    @Test
    void studentsViewContainsNoEmails() {
        var r = api.get(teacher, students());
        assertThat(TenantApi.body(r)).doesNotContain("@").doesNotContain("email");
        assertThat(TenantApi.<Map<String, Object>>json(r, "$.items[0]")).containsOnlyKeys("userId", "badges");
    }

    @Test
    void studentsViewIsStablyOrdered() {
        var first = TenantApi.<List<String>>json(api.get(teacher, students()), "$.items[*].userId");
        var second = TenantApi.<List<String>>json(api.get(teacher, students()), "$.items[*].userId");
        List<String> sorted = new ArrayList<>(first);
        sorted.sort(Comparator.comparing(UUID::fromString));
        assertThat(first).isEqualTo(second).isEqualTo(sorted);
    }

    // ---------------------------------------------------------------- autenticación

    @Test
    void unauthenticatedIs401() {
        assertThat(mvc.get().uri(ME).header("Host", t.host()).exchange()).hasStatus(401);
        assertThat(mvc.get().uri(students()).header("Host", t.host()).exchange()).hasStatus(401);
    }
}
