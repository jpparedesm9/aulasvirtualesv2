package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.auth.AccountConfirmations;
import cloud.aulasvirtuales.lms.catalog.CourseVisibilityChanged;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

@RecordApplicationEvents
class MembershipPrerequisitesTest extends MembershipTestSupport {

    @Autowired UserAccounts accounts;
    @Autowired AccountConfirmations confirmations;
    @Autowired Courses courses;
    @Autowired ApplicationEvents events;
    @Autowired TransactionTemplate tx;

    private UserAccount pending(String username) {
        return TenantContext.runAs(t.tenantId(), () -> accounts.createPending(new NewUser(username, username + "@x.test", "Socio " + username, "ClaveSocio123", "es")));
    }

    private int login(String login, String password) {
        return mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange().getResponse().getStatus();
    }

    @Test
    void pendingAccountsCannotSignInAndOnlyPendingOnesCanBeDeleted() {
        UserAccount u = pending("socia1");
        assertThat(u.status()).isEqualTo(UserAccount.UserStatusView.PENDING);
        assertThat(login("socia1@x.test", "ClaveSocio123")).isEqualTo(403);
        assertThatThrownBy(() -> pending("socia1")).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT));
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.deleteIfPending(t.adminUserId()))).isFalse();
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.deleteIfPending(u.id()))).isTrue();
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.findById(u.id()))).isEmpty();
    }

    @Test
    void theConfirmationLinkGoesOnlyToPendingAccountsAndWorksOnce() {
        UserAccount u = pending("socia2");
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> confirmations.sendConfirmation(u.id(), Duration.ofHours(24))));
        assertThat(mails.sent()).hasSize(1);
        Matcher m = Pattern.compile("https://" + Pattern.quote(t.host()) + "/unirse/confirmar\\?token=([A-Za-z0-9_-]+)").matcher(mails.sent().get(0).body());
        assertThat(m.find()).isTrue();
        String token = m.group(1);
        UUID confirmed = TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> confirmations.consumeConfirmation(token)));
        assertThat(confirmed).isEqualTo(u.id());
        assertThatThrownBy(() -> TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> confirmations.consumeConfirmation(token))))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TOKEN_INVALID));
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> confirmations.sendConfirmation(t.adminUserId(), Duration.ofHours(24))));
        assertThat(mails.sent()).hasSize(1);   // una cuenta ACTIVE no recibe nada
    }

    @Test
    void visibleCoursesExcludeHiddenOnesAndVisibilityChangesArePublishedOnce() {
        String visible = course("PRE-A", true);
        String hidden = course("PRE-B", false);
        String category = TenantApi.json(api.post(admin, "/api/tenant/categories", "{\"name\":\"Oculta\",\"visible\":false}"), "$.id");
        String inHiddenCategory = TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"PRE-C\",\"fullName\":\"Curso PRE-C\",\"categoryId\":\"" + category + "\"}"), "$.id");
        List<String> ids = TenantContext.runAs(t.tenantId(), () -> courses.visibleCourses()).stream().map(c -> c.id().toString()).toList();
        assertThat(ids).contains(visible).doesNotContain(hidden, inHiddenCategory);
        api.patch(admin, "/api/tenant/courses/" + hidden, "{\"visible\":true}");
        api.patch(admin, "/api/tenant/courses/" + hidden, "{\"fullName\":\"Otro nombre\"}");   // sin cambio de visibilidad: sin evento
        assertThat(events.stream(CourseVisibilityChanged.class).filter(e -> e.courseId().equals(UUID.fromString(hidden))))
                .singleElement().extracting(CourseVisibilityChanged::visible).isEqualTo(true);
    }
}
