package cloud.aulasvirtuales.lms.scorm.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * Tope del cuerpo del {@code commit} de un módulo: {@link #MAX_BYTES} bytes (el doble del tope de 256 KiB del {@code cmi} fusionado, para
 * el escapado del JSON), comprobado ANTES de que Jackson lo lea entero: la ruta es del estudiante y de alta frecuencia. Un Content-Length
 * mayor se rechaza sin leer nada; sin él (o si miente) se leen como mucho {@code MAX_BYTES + 1} bytes. Por encima del tope, el mismo 422
 * que un {@code cmi} demasiado grande ({@code VALIDATION} con {@code cmi} {@code tooLarge}), que la contenedora ya sabe tratar.
 */
@ControllerAdvice(assignableTypes = TrackController.class)
class CommitBodyLimitAdvice extends RequestBodyAdviceAdapter {

    static final int MAX_BYTES = 524_288;

    @Override
    public boolean supports(MethodParameter methodParameter, Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        return methodParameter.getContainingClass() == TrackController.class;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage inputMessage, MethodParameter parameter, Type targetType,
                                           Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        HttpHeaders headers = inputMessage.getHeaders();
        if (headers.getContentLength() > MAX_BYTES) throw tooLarge();
        byte[] body = inputMessage.getBody().readNBytes(MAX_BYTES + 1);
        if (body.length > MAX_BYTES) throw tooLarge();
        return new HttpInputMessage() {
            @Override public InputStream getBody() { return new ByteArrayInputStream(body); }
            @Override public HttpHeaders getHeaders() { return headers; }
        };
    }

    private static DomainException tooLarge() {
        return new DomainException(ErrorCode.VALIDATION).withProperty("errors", List.of(Map.of("field", "cmi", "reason", "tooLarge")));
    }
}
