package cloud.aulasvirtuales.lms.quiz.internal.grading;

/** Un fallo de validación de un campo; el servicio lo convierte en {@code errors:[{field, reason}]} del 422 {@code VALIDATION}. */
public record FieldError(String field, String reason) {}
