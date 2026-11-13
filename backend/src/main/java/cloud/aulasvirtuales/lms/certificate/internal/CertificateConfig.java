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
    static CertificateConfig disabled(UUID courseId) { return disabled(courseId, DEFAULT_MIN_GRADE); }

    /** Como {@link #disabled(UUID)}, con la nota mínima propuesta (la del curso, para la pantalla de gestión). */
    static CertificateConfig disabled(UUID courseId, int minGradePercent) {
        return new CertificateConfig(courseId, false, false, null, minGradePercent, false);
    }

    boolean enabled() { return participation || approval; }
}
