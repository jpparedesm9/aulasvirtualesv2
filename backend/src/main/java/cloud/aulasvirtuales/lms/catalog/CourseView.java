package cloud.aulasvirtuales.lms.catalog;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Class: CourseView
 *
 * Vista de un curso para otros módulos.
 *
 * About:
 *
 *    - {@code nodeId} - su nodo en el árbol de contextos (donde se asignan roles).
 *    - {@code groupMode} - cómo trata el curso a sus paralelos (NONE, VISIBLE o SEPARATE).
 *    - {@code periodId} - su periodo académico (nulo si no tiene).
 *    - {@code readOnly} - su periodo está cerrado; ninguna escritura del curso se acepta hasta que alguien lo reabra.
 *    - {@code hours} - duración del curso en horas (nula si no se ha fijado).
 */
public record CourseView(UUID id, UUID categoryId, long nodeId, String shortName, String fullName, String idNumber,
                         String summary, boolean visible, Instant startAt, Instant endAt,
                         String groupMode, UUID periodId, boolean readOnly, BigDecimal hours) {

    /**
     * Function: requireWritable
     *
     * Puerta de escritura: falla si el curso es de solo lectura. Va después de comprobar el permiso (así quien no puede escribir recibe 403 y
     * no 409).
     *
     * Throws:
     *
     *    DomainException con {@code COURSE_READ_ONLY} (409).
     */
    public void requireWritable() {
        if (readOnly) throw new DomainException(ErrorCode.COURSE_READ_ONLY);
    }
}
