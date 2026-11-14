package cloud.aulasvirtuales.lms.scorm.internal;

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
import tools.jackson.databind.JsonNode;

/**
 * Lectura de un cuerpo JSON campo a campo, juntando los errores en vez de cortar en el primero (422 {@code VALIDATION} con
 * {@code errors:[{field, reason}]}, como los cuestionarios). Distingue «no vino» ({@link #has} falso: no se cambia) de «vino nulo» (se
 * quita). Cada lector devuelve nulo si el campo falta, es nulo o es inválido (en este caso, anotando el error).
 */
final class ScormInput {

    /** Un error de un campo: {@code reason} es un código estable ({@code range}, {@code invalid}, {@code required}…). */
    record FieldError(String field, String reason) { }

    private final JsonNode body;
    private final List<FieldError> errors = new ArrayList<>();

    ScormInput(JsonNode body) {
        this.body = body;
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

    /**
     * ¿Vino con valor? Un campo que no admite «sin valor» enviado como {@code null} anota {@code required}; si no vino, {@code false} sin
     * error (no se cambia).
     */
    boolean required(String field) {
        if (!has(field)) return false;
        if (!present(field)) {
            error(field, "required");
            return false;
        }
        return true;
    }

    private JsonNode node(String field) { return present(field) ? body.get(field) : null; }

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

    Boolean bool(String field) {
        JsonNode n = node(field);
        if (n == null) return null;
        if (!n.isBoolean()) return error(field, "invalid");
        return n.booleanValue();
    }

    /** Un objeto JSON; si el campo es de otro tipo, {@code invalid}. */
    JsonNode object(String field) {
        JsonNode n = node(field);
        if (n == null) return null;
        if (!n.isObject()) return error(field, "invalid");
        return n;
    }

    String text(String field) {
        JsonNode n = node(field);
        if (n == null) return null;
        if (!n.isString()) return error(field, "invalid");
        return n.asString();
    }

    /** El nombre exacto de una constante del enum; si no, {@code invalid}. */
    <E extends Enum<E>> E oneOf(String field, Class<E> type) {
        String v = text(field);
        if (v == null) return null;
        for (E e : type.getEnumConstants()) {
            if (e.name().equals(v)) return e;
        }
        return error(field, "invalid");
    }

    <T> T error(String field, String reason) {
        errors.add(new FieldError(field, reason));
        return null;
    }

    /** 422 con los errores juntados, si hay alguno. */
    void throwIfInvalid() {
        if (!errors.isEmpty()) throw invalid(errors);
    }

    static DomainException invalid(List<FieldError> errors) {
        return new DomainException(ErrorCode.VALIDATION).withProperty("errors",
                errors.stream().map(e -> Map.of("field", e.field(), "reason", e.reason())).toList());
    }

    static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
