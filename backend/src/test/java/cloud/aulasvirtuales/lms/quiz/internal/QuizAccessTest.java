package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Quién rinde: matrícula vigente con un rol de estudiante, sin editar ni calificar el curso (spec §11). */
class QuizAccessTest extends QuizFlowSupport {

    @Autowired QuizAccess access;

    private boolean canAttempt(UUID userId) {
        return TenantContext.runAs(t.tenantId(), () -> access.canAttempt(UUID.fromString(courseId), userId));
    }

    @Test
    void onlyAnEnrolledStudentWhoNeitherEditsNorGrades() {
        // un rol de curso que no es de estudiante y no edita ni califica (p. ej. un observador)
        tenantSql(j -> j.update("INSERT INTO role (id, tenant_id, code, name, archetype, sort_order) VALUES (?, ?, 'observador', 'Observador', 'TEACHER', 50)",
                UUID.randomUUID(), t.tenantId()));
        UUID observer = UUID.fromString(api.createUser(admin, "observa"));
        enrol(courseId, observer, "observador");
        UUID loose = UUID.fromString(api.createUser(admin, "suelto"));

        assertThat(canAttempt(studentId)).isTrue();
        assertThat(canAttempt(teacherId)).isFalse();
        assertThat(canAttempt(observer)).isFalse();
        assertThat(canAttempt(loose)).isFalse();
    }
}
