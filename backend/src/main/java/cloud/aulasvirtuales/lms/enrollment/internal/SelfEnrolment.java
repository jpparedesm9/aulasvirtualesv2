package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.enrollment.internal.EnrollmentService.KeyCheck;
import cloud.aulasvirtuales.lms.enrollment.internal.EnrollmentService.SelfEnrolStep;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Enrollment;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Automatrícula de quien tiene la sesión (≈ {@code enrol/self:enrolself}). Comprobar la clave de matrícula es un Argon2 (16 MiB y
 * decenas de milisegundos, a propósito, con un tope de cálculos a la vez) y se hace aquí, sin transacción abierta:
 * {@link EnrollmentService#selfEnrol} decide en una transacción corta y, si le falta saber si la clave vale para un método, lo dice
 * sin escribir nada; se calcula y se repite el paso. Así un aula que se matricula a la vez con la clave no retiene las conexiones
 * del pool mientras calcula ni mientras espera turno para calcular.
 *
 * <p>Sin clave en el método hay un solo paso. Los cálculos por petición siguen acotados por
 * {@link EnrollmentService#MAX_KEY_CHECKS_PER_REQUEST} y los intentos por persona y método, por el freno de claves.
 */
@Component
public class SelfEnrolment {

    private final EnrollmentService enrollment;
    private final PasswordHasher hasher;

    public SelfEnrolment(EnrollmentService enrollment, PasswordHasher hasher) {
        this.enrollment = enrollment;
        this.hasher = hasher;
    }

    public Enrollment enrol(UUID courseId, UUID methodId, String key) {
        Map<UUID, KeyCheck> checked = new HashMap<>();
        while (true) {
            SelfEnrolStep step = enrollment.selfEnrol(courseId, methodId, key, checked);
            if (step.done()) return step.enrollment();
            checked.put(step.methodId(), new KeyCheck(step.keyHash(), hasher.matches(key, step.keyHash())));
        }
    }
}
