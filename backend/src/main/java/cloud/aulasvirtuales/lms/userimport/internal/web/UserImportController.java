package cloud.aulasvirtuales.lms.userimport.internal.web;

import cloud.aulasvirtuales.lms.userimport.internal.UserCsv;
import cloud.aulasvirtuales.lms.userimport.internal.UserImportService;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Carga masiva de usuarios por CSV. El cuerpo es el archivo tal cual ({@code text/csv}), leído con tope de bytes. */
@RestController
@RequestMapping("/api/tenant/user-imports")
public class UserImportController {

    private final UserImportService service;

    public UserImportController(UserImportService service) {
        this.service = service;
    }

    /** Lo que pasaría con cada fila y el resumen (cuentas nuevas, existentes, asignaciones, errores, cupos). No escribe nada. */
    @PostMapping(value = "/preview", consumes = {"text/csv", MediaType.TEXT_PLAIN_VALUE})
    @PreAuthorize("@perm.has('users:manage')")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = {
            @Content(mediaType = "text/csv", schema = @Schema(type = "string")),
            @Content(mediaType = MediaType.TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))})
    public UserImportService.Preview preview(HttpServletRequest request) {
        return service.preview(readBody(request));
    }

    /**
     * Los bytes del cuerpo, sin leer más de {@link UserCsv#MAX_BYTES} + 1: lo que pasa del tope lo rechaza {@link UserCsv#parse}
     * ({@code IMPORT_FILE_INVALID}, {@code too-large}) sin cargar el resto. El charset del Content-Type no cuenta: el archivo es UTF-8.
     */
    static byte[] readBody(HttpServletRequest request) {
        try {
            return request.getInputStream().readNBytes(UserCsv.MAX_BYTES + 1);
        } catch (IOException e) {
            throw new HttpMessageNotReadableException("I/O error while reading input message", e, new ServletServerHttpRequest(request));
        }
    }
}
