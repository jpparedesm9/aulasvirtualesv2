package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.internal.web.PreferenceDtos.MutedCourse;
import cloud.aulasvirtuales.lms.notification.internal.web.PreferenceDtos.PreferenceType;
import cloud.aulasvirtuales.lms.notification.internal.web.PreferenceDtos.PreferencesView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.TestNotificationTypes;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class NotificationPreferencesTest extends AbstractIntegrationTest {

    @Autowired NotificationPreferences preferences;
    @Autowired TestFixtures fixtures;
    @Autowired MockMvcTester mvc;

    UUID tenant;
    UUID ana;
    UUID course;

    @BeforeEach
    void seed() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("npf");
        tenant = t.tenantId();
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        ana = UUID.fromString(api.createUser(admin, "ana"));
        course = UUID.fromString(TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"F1\",\"fullName\":\"Curso F\"}"), "$.id"));
    }

    <T> T inTenant(Supplier<T> action) { return TenantContext.runAs(tenant, action); }

    PreferencesView view(Locale locale) { return inTenant(() -> preferences.get(ana, locale)); }

    PreferenceType type(PreferencesView v, String code) { return v.types().stream().filter(p -> p.code().equals(code)).findFirst().orElseThrow(); }

    void setType(String code, NotificationMode mode) { inTenant(() -> { preferences.setType(ana, code, mode); return null; }); }

    void setCourse(UUID courseId, NotificationMode mode) { inTenant(() -> { preferences.setCourse(ana, courseId, mode); return null; }); }

    @Test
    void listsRegisteredTypesExceptSystemOnesWithEffectiveMode() {
        PreferencesView v = view(Locale.forLanguageTag("es"));

        assertThat(v.types()).extracting(PreferenceType::code).contains(TestNotificationTypes.ALL, TestNotificationTypes.BELL, TestNotificationTypes.MUST)
                .noneMatch(c -> c.startsWith("system."));
        PreferenceType bell = type(v, TestNotificationTypes.BELL);
        assertThat(bell.defaultMode()).isEqualTo(NotificationMode.IN_APP);
        assertThat(bell.mode()).isEqualTo(NotificationMode.IN_APP);
        assertThat(bell.mandatory()).isFalse();
        assertThat(type(v, TestNotificationTypes.MUST).mandatory()).isTrue();
        assertThat(v.courses()).isEmpty();
    }

    @Test
    void effectiveModeIsTheUsersTypePreferenceElseTheDefault() {
        setType(TestNotificationTypes.BELL, NotificationMode.NONE);

        PreferencesView v = view(Locale.forLanguageTag("es"));
        assertThat(type(v, TestNotificationTypes.BELL).mode()).isEqualTo(NotificationMode.NONE);
        assertThat(type(v, TestNotificationTypes.BELL).defaultMode()).isEqualTo(NotificationMode.IN_APP);
        assertThat(type(v, TestNotificationTypes.ALL).mode()).isEqualTo(NotificationMode.ALL);
    }

    @Test
    void nullDeletesTheTypeException() {
        setType(TestNotificationTypes.BELL, NotificationMode.NONE);
        setType(TestNotificationTypes.BELL, null);

        assertThat(type(view(Locale.forLanguageTag("es")), TestNotificationTypes.BELL).mode()).isEqualTo(NotificationMode.IN_APP);
    }

    @Test
    void aMandatoryTypeCannotBeChanged() {
        assertThatThrownBy(() -> setType(TestNotificationTypes.MUST, NotificationMode.NONE))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
    }

    @Test
    void systemAndUnknownTypesAre404() {
        for (String code : new String[] {"system.test", "no.existe"}) {
            assertThatThrownBy(() -> setType(code, NotificationMode.NONE))
                    .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
        }
    }

    @Test
    void courseExceptionIsListedSeparatelyAndNullDeletesIt() {
        setCourse(course, NotificationMode.NONE);
        assertThat(view(Locale.forLanguageTag("es")).courses()).containsExactly(new MutedCourse(course, NotificationMode.NONE));

        setCourse(course, null);
        assertThat(view(Locale.forLanguageTag("es")).courses()).isEmpty();
    }

    @Test
    void anUnknownCourseIs404() {
        assertThatThrownBy(() -> setCourse(UUID.randomUUID(), NotificationMode.NONE))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND));
    }
}
