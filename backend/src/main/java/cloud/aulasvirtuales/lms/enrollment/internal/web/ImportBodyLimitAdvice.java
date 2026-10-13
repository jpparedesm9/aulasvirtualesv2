package cloud.aulasvirtuales.lms.enrollment.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * Tope del cuerpo JSON de la importación de matrículas: {@link #MAX_BYTES} bytes, comprobado ANTES de que Jackson lo lea
 * (el {@code @Size} de las filas se evalúa con todas ya construidas). Un Content-Length mayor se rechaza sin leer nada; sin él
 * (o si miente) se leen como mucho {@code MAX_BYTES + 1} bytes. Por encima del tope: VALIDATION (422).
 */
@ControllerAdvice(assignableTypes = EnrollmentController.class)
class ImportBodyLimitAdvice extends RequestBodyAdviceAdapter {

    static final int MAX_BYTES = 5_000_000;

    @Override
    public boolean supports(MethodParameter methodParameter, Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        return targetType == EnrollmentController.ImportBody.class;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage inputMessage, MethodParameter parameter, Type targetType,
                                           Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        HttpHeaders headers = inputMessage.getHeaders();
        if (headers.getContentLength() > MAX_BYTES) throw new DomainException(ErrorCode.VALIDATION);
        byte[] body = inputMessage.getBody().readNBytes(MAX_BYTES + 1);
        if (body.length > MAX_BYTES) throw new DomainException(ErrorCode.VALIDATION);
        return new HttpInputMessage() {
            @Override public InputStream getBody() { return new ByteArrayInputStream(body); }
            @Override public HttpHeaders getHeaders() { return headers; }
        };
    }
}
