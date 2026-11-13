package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.grading.FieldError;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Lectura de un cuerpo JSON campo a campo, juntando los errores en vez de cortar en el primero (422 {@code VALIDATION} con
 * {@code errors:[{field, reason}]}, como el banco). Distingue «no vino» ({@link #has} falso: no se cambia) de «vino nulo» (se quita).
 * Cada lector devuelve nulo si el campo falta, es nulo o es inválido (en este caso, anotando el error con el nombre de campo dado).
 */
final class QuizInput {

    private final JsonNode body;
    private final String prefix;
    private final List<FieldError> errors;

    QuizInput(JsonNode body) {
        this(body, "", new ArrayList<>());
    }

    private QuizInput(JsonNode body, String prefix, List<FieldError> errors) {
        this.body = body;
        this.prefix = prefix;
        this.errors = errors;
    }

    /** Lector de un objeto anidado que anota en esta misma lista, con los campos como {@code prefix.campo} (p. ej. {@code slots[2].points}). */
    QuizInput nested(JsonNode child, String childPrefix) {
        return new QuizInput(child, childPrefix + ".", errors);
    }

    /** ¿Es el cuerpo un objeto JSON? Si no lo es, ya anota {@code field=invalid}. */
    boolean requireObject(String field) {
        if (body != null && body.isObject()) return true;
        error(field, "invalid");
        return false;
    }

    boolean has(String field) { return body != null && body.isObject() && body.has(field); }

    /** ¿Vino el campo con un valor no nulo? */
    boolean present(String field) { return has(field) && !body.get(field).isNull(); }

    JsonNode node(String field) { return present(field) ? body.get(field) : null; }

    /** Fecha ISO-8601 con zona (p. ej. {@code 2026-12-01T13:00:00Z}), recortada a microsegundos (lo que guarda Postgres). */
    Instant instant(String field) {
        JsonNode n = node(field);
        if (n == null) return null;
        if (!n.isString()) return error(field, "invalid");
        try {
            return OffsetDateTime.parse(n.asString()).toInstant().truncatedTo(ChronoUnit.MICROS);
        } catch (DateTimeParseException e) {
            return error(field, "invalid");
        }
    }

    /** Entero en [min, max]. */
    Integer integer(String field, int min, int max) {
        JsonNode n = node(field);
        if (n == null) return null;
        if (!n.isIntegralNumber()) return error(field, "invalid");
        if (!n.canConvertToInt()) return error(field, "range");
        int v = n.intValue();
        if (v < min || v > max) return error(field, "range");
        return v;
    }

    /** Número decimal (sin rango: quien llama lo valida). */
    BigDecimal decimal(String field) {
        JsonNode n = node(field);
        if (n == null) return null;
        if (!n.isNumber()) return error(field, "invalid");
        return n.decimalValue();
    }

    /** Id (UUID en texto). */
    UUID uuid(String field) {
        String v = text(field);
        if (v == null) return null;
        try {
            return UUID.fromString(v);
        } catch (IllegalArgumentException e) {
            return error(field, "invalid");
        }
    }

    String text(String field) {
        JsonNode n = node(field);
        if (n == null) return null;
        if (!n.isString()) return error(field, "invalid");
        return n.asString();
    }

    Boolean bool(String field) {
        JsonNode n = node(field);
        if (n == null) return null;
        if (!n.isBoolean()) return error(field, "invalid");
        return n.booleanValue();
    }

    /** Un valor de {@code allowed} (texto exacto). */
    String oneOf(String field, List<String> allowed) {
        String v = text(field);
        if (v == null) return null;
        if (!allowed.contains(v)) return error(field, "invalid");
        return v;
    }

    <T> T error(String field, String reason) {
        errors.add(new FieldError(prefix + field, reason));
        return null;
    }

    boolean ok() { return errors.isEmpty(); }

    /** 422 con los errores juntados, si hay alguno. */
    void throwIfInvalid() {
        if (!errors.isEmpty()) throw invalid(errors);
    }

    static DomainException invalid(String field, String reason) {
        return invalid(List.of(new FieldError(field, reason)));
    }

    static DomainException invalid(List<FieldError> errors) {
        return new DomainException(ErrorCode.VALIDATION).withProperty("errors",
                errors.stream().map(e -> Map.of("field", e.field(), "reason", e.reason())).toList());
    }

    static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
