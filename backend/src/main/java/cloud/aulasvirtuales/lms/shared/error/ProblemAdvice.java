package cloud.aulasvirtuales.lms.shared.error;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Class: ProblemAdvice
 *
 * Traductor único de excepciones a respuestas RFC 9457 (problem+json). Toda respuesta de error lleva {@code type} (con el slug del
 * {@link ErrorCode}), {@code title}, {@code detail} localizado y la propiedad {@code code}. Orden de decisión: {@link DomainException}
 * con su código; seguridad de método (403) y autenticación (401); violación de integridad (409); base no disponible (503 con
 * Retry-After); cualquier otra cosa (500, sin exponer la causa al cliente). Los errores de validación y los internos de Spring MVC
 * mantienen su forma estándar con {@code code} = {@code HTTP_<estado>}.
 */
@RestControllerAdvice
public class ProblemAdvice extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemAdvice.class);
    private static final String TYPE_BASE = "https://aulasvirtuales.cloud/problems/";
    /** Reintento sugerido en un 503 SERVICE_BUSY: lo que tarda en soltarse una conexión en una petición normal, con margen. */
    private static final int RETRY_AFTER_BUSY_SECONDS = 2;
    private final Messages messages;

    public ProblemAdvice(Messages messages) {
        this.messages = messages;
    }

    /**
     * Function: handleDomain
     *
     * Responde con el estado del código de la excepción, su mensaje localizado y sus propiedades. Si hay una propiedad numérica
     * {@code retryAfterSeconds} la repite en la cabecera Retry-After.
     *
     * Parameters:
     *
     *    ex - Excepción de negocio.
     *
     * Returns:
     *
     *    Respuesta problem+json.
     */
    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ProblemDetail> handleDomain(DomainException ex) {
        ProblemDetail pd = problem(ex.code(), ex.args());
        pd.setDetail(messages.get(ex.messageKey(), ex.args()));
        ex.properties().forEach(pd::setProperty);
        HttpHeaders headers = new HttpHeaders();
        // Un 503 con reintento sugerido (p. ej. AI_BUSY) lo anuncia también en la cabecera estándar.
        if (ex.properties().get("retryAfterSeconds") instanceof Number n) headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(n.longValue()));
        return ResponseEntity.status(ex.code().status()).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(pd);
    }

    /**
     * Function: handleAccessDenied
     *
     * Seguridad de método (@PreAuthorize) lanza dentro de MVC: sin esto caería en el catch-all como 500.
     *
     * Parameters:
     *
     *    ex - Acceso denegado.
     *
     * Returns:
     *
     *    Problema {@code FORBIDDEN} (403).
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleAccessDenied(AccessDeniedException ex) {
        return problem(ErrorCode.FORBIDDEN);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ProblemDetail handleAuthentication(AuthenticationException ex) {
        return problem(ErrorCode.UNAUTHORIZED);
    }

    /**
     * Function: handleIntegrity
     *
     * Una restricción de unicidad/clave que escapó a las comprobaciones previas (carrera entre dos peticiones): conflicto, no 500.
     * El registro lleva solo la restricción y el SQLState: el mensaje de PostgreSQL copia la fila entera («Failing row contains (…)»),
     * con datos de la persona o, en {@code withdrawal}, la pista y el destino cifrado (F2).
     */
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public ProblemDetail handleIntegrity(org.springframework.dao.DataIntegrityViolationException ex) {
        java.sql.SQLException sql = null;
        for (Throwable c = ex; c != null && sql == null; c = c.getCause() == c ? null : c.getCause()) {
            if (c instanceof java.sql.SQLException e) sql = e;
        }
        if (sql == null) {
            log.warn("Data integrity violation: {} (no driver detail)", ex.getClass().getSimpleName());
        } else {
            String constraint = sql instanceof org.postgresql.util.PSQLException pg && pg.getServerErrorMessage() != null
                    ? pg.getServerErrorMessage().getConstraint() : null;
            log.warn("Data integrity violation: constraint={} sqlState={}", constraint, sql.getSQLState());
        }
        return problem(ErrorCode.CONFLICT);
    }

    /**
     * Function: handleDatabaseUnavailable
     *
     * El pool no entregó una conexión dentro de {@code spring.datasource.hikari.connection-timeout}, o la base no responde: 503
     * {@code SERVICE_BUSY} con reintento sugerido, no 500 (ADR-0129). Una sola línea con la causa y sin traza: bajo saturación llegan
     * cientos iguales. El mensaje de Hikari y el del driver al conectar no llevan datos de personas.
     */
    @ExceptionHandler({org.springframework.transaction.CannotCreateTransactionException.class,
            org.springframework.jdbc.CannotGetJdbcConnectionException.class,
            org.springframework.dao.DataAccessResourceFailureException.class})
    public ResponseEntity<ProblemDetail> handleDatabaseUnavailable(Exception ex) {
        Throwable root = ex;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        log.warn("Database unavailable: {}: {}", root.getClass().getSimpleName(), root.getMessage());
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER_BUSY_SECONDS));
        return ResponseEntity.status(ErrorCode.SERVICE_BUSY.status()).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(ErrorCode.SERVICE_BUSY));
    }

    /**
     * Function: handleUnexpected
     *
     * Último recurso: registra la excepción y responde 500 {@code INTERNAL_ERROR} sin exponer detalles. Para los fallos del SDK de vídeo
     * registra solo estado y código (su mensaje puede llevar el host o parte del cuerpo de la respuesta).
     *
     * Parameters:
     *
     *    ex - Excepción no prevista.
     *
     * Returns:
     *
     *    Problema {@code INTERNAL_ERROR} (500).
     */
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        if (ex instanceof com.kiwikoders.video.VideoServiceException v) {
            // el mensaje del SDK puede llevar el host (fallo de red) o el error.message del cuerpo: solo estado y código, sin traza
            log.error("Unhandled video service exception: {} {}", v.status(), v.code());
        } else {
            log.error("Unhandled exception", ex);
        }
        return problem(ErrorCode.INTERNAL_ERROR);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
        if (response != null && response.getBody() instanceof ProblemDetail pd) {
            pd.setType(URI.create(TYPE_BASE + "http-" + statusCode.value()));
            pd.setProperty("code", "HTTP_" + statusCode.value());
        }
        return response;
    }

    /**
     * Function: handleMaxUploadSizeExceededException
     *
     * Un archivo multipart por encima de {@code spring.servlet.multipart.max-file-size} (10 MiB; hoy solo la importación de preguntas
     * recibe multipart): el mismo 422 {@code IMPORT_FILE_INVALID} ({@code upload-too-large}) que da el servicio, no un 413.
     */
    @Override
    protected ResponseEntity<Object> handleMaxUploadSizeExceededException(
            org.springframework.web.multipart.MaxUploadSizeExceededException ex, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        DomainException tooLarge = new DomainException(ErrorCode.IMPORT_FILE_INVALID,
                new org.springframework.context.support.DefaultMessageSourceResolvable(new String[]{"import.file.upload-too-large"},
                        "upload-too-large")).withProperty("reason", "upload-too-large");
        ResponseEntity<ProblemDetail> r = handleDomain(tooLarge);
        return ResponseEntity.status(r.getStatusCode()).headers(r.getHeaders()).body(r.getBody());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail pd = problem(ErrorCode.VALIDATION);
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> Map.of("field", fe.getField(), "message", String.valueOf(fe.getDefaultMessage())))
                .toList();
        pd.setProperty("errors", errors);
        return ResponseEntity.status(pd.getStatus()).headers(headers).body(pd);
    }

    /**
     * Function: problem
     *
     * Construye el problema estándar de un código: estado, type, title, detail localizado y propiedad {@code code}.
     *
     * Parameters:
     *
     *    code - Código de error.
     *    args - Argumentos del mensaje.
     *
     * Returns:
     *
     *    El detalle del problema, aún sin escribir en ninguna respuesta.
     */
    public ProblemDetail problem(ErrorCode code, Object... args) {
        ProblemDetail pd = ProblemDetail.forStatus(code.status());
        pd.setType(URI.create(TYPE_BASE + code.slug()));
        pd.setTitle(code.status().getReasonPhrase());
        pd.setDetail(messages.get(code.messageKey(), args));
        pd.setProperty("code", code.name());
        return pd;
    }

    /**
     * Function: write
     *
     * Escribe el problema directamente en la respuesta (filtros y handlers de seguridad, fuera de Spring MVC).
     *
     * Parameters:
     *
     *    response - Respuesta donde escribir.
     *    pd       - Problema a serializar, con sus propiedades.
     *
     * Throws:
     *
     *    IOException si falla la escritura.
     */
    public void write(HttpServletResponse response, ProblemDetail pd) throws IOException {
        response.setStatus(pd.getStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        StringBuilder sb = new StringBuilder("{");
        field(sb, "type", String.valueOf(pd.getType())).append(',');
        field(sb, "title", pd.getTitle()).append(',');
        sb.append("\"status\":").append(pd.getStatus()).append(',');
        field(sb, "detail", pd.getDetail());
        if (pd.getProperties() != null) {
            for (Map.Entry<String, Object> e : pd.getProperties().entrySet()) {
                sb.append(',');
                string(sb, e.getKey()).append(':');
                json(sb, e.getValue());
            }
        }
        response.getWriter().write(sb.append('}').toString());
    }

    private static StringBuilder field(StringBuilder sb, String key, String value) {
        string(sb, key).append(':');
        return json(sb, value);
    }

    private static StringBuilder json(StringBuilder sb, Object value) {
        if (value == null) return sb.append("null");
        if (value instanceof Double d && !Double.isFinite(d)) return sb.append("null");
        if (value instanceof Float f && !Float.isFinite(f)) return sb.append("null");
        if (value instanceof Number || value instanceof Boolean) return sb.append(value);
        if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                string(sb, String.valueOf(e.getKey())).append(':');
                json(sb, e.getValue());
            }
            return sb.append('}');
        }
        if (value instanceof Iterable<?> items) {
            sb.append('[');
            boolean first = true;
            for (Object item : items) {
                if (!first) sb.append(',');
                first = false;
                json(sb, item);
            }
            return sb.append(']');
        }
        return string(sb, value.toString());
    }

    private static StringBuilder string(StringBuilder sb, String value) {
        sb.append('"');
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> { if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c); }
            }
        }
        return sb.append('"');
    }
}
