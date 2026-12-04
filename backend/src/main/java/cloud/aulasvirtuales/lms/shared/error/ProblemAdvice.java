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
 * Single translator of exceptions to RFC 9457 responses (problem+json). Every error response carries {@code type} (with the
 * {@link ErrorCode} slug), {@code title}, a localized {@code detail} and the {@code code} property. Decision order: {@link DomainException}
 * with its code; method security (403) and authentication (401); integrity violation (409); database unavailable (503 with
 * Retry-After); anything else (500, without exposing the cause to the client). Validation errors and Spring MVC's internal ones
 * keep their standard shape with {@code code} = {@code HTTP_<status>}.
 */
@RestControllerAdvice
public class ProblemAdvice extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemAdvice.class);
    private static final String TYPE_BASE = "https://aulasvirtuales.cloud/problems/";
    /** Suggested retry on a 503 SERVICE_BUSY: how long a connection takes to be released in a normal request, with margin. */
    private static final int RETRY_AFTER_BUSY_SECONDS = 2;
    private final Messages messages;

    public ProblemAdvice(Messages messages) {
        this.messages = messages;
    }

    /**
     * Function: handleDomain
     *
     * Responds with the exception code's status, its localized message and its properties. If there is a numeric property
     * {@code retryAfterSeconds} it repeats it in the Retry-After header.
     *
     * Parameters:
     *
     *    ex - Business exception.
     *
     * Returns:
     *
     *    problem+json response.
     */
    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ProblemDetail> handleDomain(DomainException ex) {
        ProblemDetail pd = problem(ex.code(), ex.args());
        pd.setDetail(messages.get(ex.messageKey(), ex.args()));
        ex.properties().forEach(pd::setProperty);
        HttpHeaders headers = new HttpHeaders();
        // A 503 with a suggested retry (e.g. AI_BUSY) also announces it in the standard header.
        if (ex.properties().get("retryAfterSeconds") instanceof Number n) headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(n.longValue()));
        return ResponseEntity.status(ex.code().status()).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(pd);
    }

    /**
     * Function: handleAccessDenied
     *
     * Method security (@PreAuthorize) throws inside MVC: without this it would fall into the catch-all as a 500.
     *
     * Parameters:
     *
     *    ex - Access denied.
     *
     * Returns:
     *
     *    {@code FORBIDDEN} problem (403).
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
     * A uniqueness/key constraint that escaped the prior checks (race between two requests): conflict, not 500.
     * The log carries only the constraint and the SQLState: PostgreSQL's message copies the entire row («Failing row contains (…)»),
     * with personal data or, in {@code withdrawal}, the hint and the encrypted destination (F2).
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
     * The pool did not deliver a connection within {@code spring.datasource.hikari.connection-timeout}, or the database does not respond: 503
     * {@code SERVICE_BUSY} with a suggested retry, not 500 (ADR-0129). A single line with the cause and no trace: under saturation
     * hundreds of identical ones arrive. Hikari's message and the driver's when connecting carry no personal data.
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
     * Last resort: logs the exception and responds 500 {@code INTERNAL_ERROR} without exposing details. For video SDK failures
     * it logs only status and code (its message may carry the host or part of the response body).
     *
     * Parameters:
     *
     *    ex - Unforeseen exception.
     *
     * Returns:
     *
     *    {@code INTERNAL_ERROR} problem (500).
     */
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        if (ex instanceof com.kiwikoders.video.VideoServiceException v) {
            // the SDK's message may carry the host (network failure) or the body's error.message: only status and code, no trace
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
     * A multipart file above {@code spring.servlet.multipart.max-file-size} (10 MiB). Under {@code /api/platform/documents/} it is a
     * 413 {@code DOCUMENT_FILE_TOO_LARGE}; for the question import, the same 422 {@code IMPORT_FILE_INVALID}
     * ({@code upload-too-large}) that the service gives, not a 413.
     */
    @Override
    protected ResponseEntity<Object> handleMaxUploadSizeExceededException(
            org.springframework.web.multipart.MaxUploadSizeExceededException ex, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        if (request instanceof org.springframework.web.context.request.ServletWebRequest servlet
                && servlet.getRequest().getRequestURI().startsWith("/api/platform/documents/")) {
            ResponseEntity<ProblemDetail> documents = handleDomain(new DomainException(ErrorCode.DOCUMENT_FILE_TOO_LARGE));
            return ResponseEntity.status(documents.getStatusCode()).headers(documents.getHeaders()).body(documents.getBody());
        }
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
     * Builds the standard problem for a code: status, type, title, localized detail and {@code code} property.
     *
     * Parameters:
     *
     *    code - Error code.
     *    args - Message arguments.
     *
     * Returns:
     *
     *    The problem detail, not yet written to any response.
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
     * Writes the problem directly to the response (filters and security handlers, outside Spring MVC).
     *
     * Parameters:
     *
     *    response - Response to write to.
     *    pd       - Problem to serialize, with its properties.
     *
     * Throws:
     *
     *    IOException if the write fails.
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
