package cloud.aulasvirtuales.lms.certificate.internal;

import java.util.UUID;

/**
 * Configuración del certificado de un curso ({@code course_certificate}). {@code minAttendancePercent} nulo = sin mínimo de asistencia;
 * {@code minGradePercent} solo cuenta para la aprobación.
 */
record CertificateConfig(UUID courseId, boolean participation, boolean approval, Integer minAttendancePercent,
                         int minGradePercent, boolean requireEndorsement) {

    static final int DEFAULT_MIN_GRADE = 70;

    /** Un curso que nunca se configuró: ningún tipo activo y los valores por defecto de la tabla. */
    static CertificateConfig disabled(UUID courseId) {
        return new CertificateConfig(courseId, false, false, null, DEFAULT_MIN_GRADE, false);
    }

    boolean enabled() { return participation || approval; }
}
