package cloud.aulasvirtuales.lms.shared.error;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ProblemAdvice extends ResponseEntityExceptionHandler {

    private static final String TYPE_BASE = "https://aulasvirtuales.cloud/problems/";
    private final Messages messages;

    public ProblemAdvice(Messages messages) {
        this.messages = messages;
    }

    @ExceptionHandler(DomainException.class)
    public ProblemDetail handleDomain(DomainException ex) {
        return problem(ex.code(), ex.args());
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

    public ProblemDetail problem(ErrorCode code, Object... args) {
        ProblemDetail pd = ProblemDetail.forStatus(code.status());
        pd.setType(URI.create(TYPE_BASE + code.slug()));
        pd.setTitle(code.status().getReasonPhrase());
        pd.setDetail(messages.get(code.messageKey(), args));
        pd.setProperty("code", code.name());
        return pd;
    }

    /** Escribe el problema directamente en la respuesta (filtros y handlers de seguridad, fuera de Spring MVC). */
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
                field(sb, e.getKey(), String.valueOf(e.getValue()));
            }
        }
        response.getWriter().write(sb.append('}').toString());
    }

    private static StringBuilder field(StringBuilder sb, String key, String value) {
        sb.append('"').append(key).append("\":");
        if (value == null) return sb.append("null");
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
