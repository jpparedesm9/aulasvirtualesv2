package cloud.aulasvirtuales.lms.assignment.internal.web;

import cloud.aulasvirtuales.lms.assignment.internal.AssignmentService.Spec;
import cloud.aulasvirtuales.lms.material.ItemBlock;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Cuerpos de las peticiones de tareas. Las reglas de negocio (rangos, fechas, tipos) viven en los servicios: 422. */
public final class AssignmentRequests {

    private AssignmentRequests() { }

    /**
     * Tarea nueva: al menos un tipo de entrega, {@code openAt ≤ dueAt ≤ cutoffAt} (opcionales), {@code maxPoints} en (0, 1000].
     * {@code maxFiles} (1..10, 3 por defecto), {@code maxFileBytes} (por defecto el tope de la institución) y {@code maxWords} son opcionales.
     * {@code block}: apartado de la unidad, opcional (nulo ⇒ ACTIVITIES).
     */
    public record Create(@NotBlank(message = "{validation.required}") @Size(max = 255) String title,
                         @NotBlank(message = "{validation.required}") @Size(max = 10000) String instructions,
                         boolean acceptFiles, boolean acceptText, boolean acceptLink, Integer maxFiles, Long maxFileBytes,
                         Integer maxWords, Instant openAt, Instant dueAt, Instant cutoffAt,
                         @NotNull BigDecimal maxPoints,
                         ItemBlock block) {
        public Spec toSpec() {
            return new Spec(title, instructions, acceptFiles, acceptText, acceptLink, maxFiles, maxFileBytes, maxWords, openAt, dueAt,
                    cutoffAt, maxPoints);
        }
    }

    /**
     * Edición: los campos nulos no cambian (en {@code maxWords}, {@code 0} quita el límite); las fechas se reemplazan siempre
     * (nula = sin fecha).
     */
    public record Update(@Size(max = 255) String title, @Size(max = 10000) String instructions, Boolean acceptFiles,
                         Boolean acceptText, Boolean acceptLink, Integer maxFiles, Long maxFileBytes, Integer maxWords,
                         Instant openAt, Instant dueAt, Instant cutoffAt, BigDecimal maxPoints) {
        public Spec toSpec() {
            return new Spec(title, instructions, acceptFiles, acceptText, acceptLink, maxFiles, maxFileBytes, maxWords, openAt, dueAt,
                    cutoffAt, maxPoints);
        }
    }

    /** Entrega: texto, enlace https y/o los assets ya subidos (en el orden en que se muestran). */
    public record Submit(@Size(max = 200000) String text, @Size(max = 2048) String linkUrl, List<UUID> assetIds) { }

    /** Ticket de subida de un archivo de la entrega; tipos y tope los valida el almacenamiento y la tarea. */
    public record RequestUpload(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                                @NotBlank(message = "{validation.required}") @Size(max = 255) String contentType,
                                @Min(1) long sizeBytes) { }

    /** Calificación: {@code 0 ≤ points ≤ maxPoints} con a lo más dos decimales y comentario opcional (el servicio valida: 422). */
    public record Grade(@NotNull BigDecimal points, String feedback) { }
}
