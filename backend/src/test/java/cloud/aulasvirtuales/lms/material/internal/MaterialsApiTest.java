package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** La API {@link Materials} que usan otros módulos debe dar el mismo veredicto que los endpoints, bajo cada principal. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialsApiTest extends MaterialFlowSupport {

    @Autowired Materials materials;

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    private <T> T as(String userId, Supplier<T> action) {
        UUID id = UUID.fromString(userId);
        var principal = new AuthenticatedPrincipal(id, t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return TenantContext.runAs(t.tenantId(), action);
    }

    private UUID course() { return UUID.fromString(courseId); }

    @Test
    void teacherCanEditAndView() {
        assertThat(as(teacherId, () -> materials.canEdit(course()))).isTrue();
        assertThat(as(teacherId, () -> materials.canView(course()))).isTrue();
    }

    @Test
    void studentCanViewButNotEdit() {
        assertThat(as(studentId, () -> materials.canEdit(course()))).isFalse();
        assertThat(as(studentId, () -> materials.canView(course()))).isTrue();
    }

    @Test
    void outsiderCanNeitherViewNorEdit() {
        assertThat(as(outsiderId, () -> materials.canEdit(course()))).isFalse();
        assertThat(as(outsiderId, () -> materials.canView(course()))).isFalse();
    }

    @Test
    void hiddenCourseIsNotViewableByStudentsButByTeacher() {
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}")).hasStatusOk();
        assertThat(as(studentId, () -> materials.canView(course()))).isFalse();
        assertThat(as(teacherId, () -> materials.canView(course()))).isTrue();
    }

    @Test
    void missingCourseIsNeitherViewableNorEditableAndDoesNotPoisonTheTransaction() {
        UUID missing = UUID.randomUUID();
        assertThat(as(teacherId, () -> materials.canView(missing))).isFalse();
        assertThat(as(teacherId, () -> materials.canEdit(missing))).isFalse();
    }
}
