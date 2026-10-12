package cloud.aulasvirtuales.lms.forum.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

/** Estado del espacio y permisos del llamante para la interfaz (GET /forum/space). */
class ForumSpaceFlowTest extends ForumFlowSupport {

    private String space() { return forum() + "/space"; }

    private void assertFlags(String token, boolean post, boolean announce, boolean moderate, boolean reopen) {
        var r = api.get(token, space());
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.courseId")).isEqualTo(courseId);
        assertThat(TenantApi.<Boolean>json(r, "$.canPost")).isEqualTo(post);
        assertThat(TenantApi.<Boolean>json(r, "$.canAnnounce")).isEqualTo(announce);
        assertThat(TenantApi.<Boolean>json(r, "$.canModerate")).isEqualTo(moderate);
        assertThat(TenantApi.<Boolean>json(r, "$.canReopen")).isEqualTo(reopen);
    }

    private void endCourse() {
        Instant end = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"endAt\":\"%s\"}".formatted(end))).hasStatusOk();
    }

    @Test
    void studentSeesPostButNotAnnounceModerateReopen() {
        assertFlags(student, true, false, false, false);
        var r = api.get(student, space());
        assertThat(TenantApi.<Boolean>json(r, "$.writable")).isTrue();
        assertThat(TenantApi.<Boolean>json(r, "$.reopened")).isFalse();
    }

    @Test
    void teacherSeesAnnounceAndModerateButNotReopen() {
        assertFlags(teacher, true, true, true, false);
    }

    @Test
    void adminSeesAllFlags() {
        assertFlags(admin, true, true, true, true);
    }

    @Test
    void outsiderGets404() {
        assertThat(api.get(outsider, space())).hasStatus(404);
    }

    @Test
    void courseEndedMakesWritableFalseAndReopenedFlagFollowsReopen() {
        endCourse();
        var ended = api.get(student, space());
        assertThat(TenantApi.<Boolean>json(ended, "$.writable")).isFalse();
        assertThat(TenantApi.<Boolean>json(ended, "$.reopened")).isFalse();
        assertThat(TenantApi.<Boolean>json(ended, "$.canPost")).isTrue();   // capacidad, no combinada con writable

        assertThat(api.put(admin, forum() + "/reopen", "{}")).hasStatus(204);
        var reopened = api.get(student, space());
        assertThat(TenantApi.<Boolean>json(reopened, "$.writable")).isTrue();
        assertThat(TenantApi.<Boolean>json(reopened, "$.reopened")).isTrue();

        assertThat(api.delete(admin, forum() + "/reopen")).hasStatus(204);
        var closed = api.get(student, space());
        assertThat(TenantApi.<Boolean>json(closed, "$.writable")).isFalse();
        assertThat(TenantApi.<Boolean>json(closed, "$.reopened")).isFalse();
    }

    @Test
    void responseIsNoStore() {
        assertThat(api.get(student, space())).hasStatusOk().headers().hasValue("Cache-Control", "no-store");
    }
}
