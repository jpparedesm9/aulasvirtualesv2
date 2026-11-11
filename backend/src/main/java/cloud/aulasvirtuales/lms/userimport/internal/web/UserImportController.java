package cloud.aulasvirtuales.lms.userimport.internal.web;

import cloud.aulasvirtuales.lms.userimport.internal.UserCsv;
import cloud.aulasvirtuales.lms.userimport.internal.UserImportService;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Carga masiva de usuarios por CSV. El cuerpo es el archivo tal cual ({@code text/csv}), leído con tope de bytes. */
@RestController
@RequestMapping("/api/tenant/user-imports")
public class UserImportController {

    private static final MediaType CSV = MediaType.parseMediaType("text/csv;charset=UTF-8");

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
     * Lanza la carga en segundo plano (202): guarda el trabajo y sus filas y responde sin procesarlas. 409 {@code IMPORT_BUSY} si ya hay
     * una en curso, 409 {@code IMPORT_EXCEEDS_PLAN} (con {@code newAccounts} y {@code freeSeats}) si las cuentas nuevas no caben, 422
     * {@code IMPORT_FILE_INVALID} si el archivo no se puede leer o ninguna fila es válida.
     */
    @PostMapping(consumes = {"text/csv", MediaType.TEXT_PLAIN_VALUE})
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize("@perm.has('users:manage')")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = {
            @Content(mediaType = "text/csv", schema = @Schema(type = "string")),
            @Content(mediaType = MediaType.TEXT_PLAIN_VALUE, schema = @Schema(type = "string"))})
    public UserImportService.JobDto launch(HttpServletRequest request, @RequestParam(defaultValue = "true") boolean sendWelcome) {
        return service.launch(readBody(request), sendWelcome);
    }

    /** Los trabajos de los últimos 30 días (y el activo), más recientes primero. */
    @GetMapping
    @PreAuthorize("@perm.has('users:manage')")
    public List<UserImportService.JobDto> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("@perm.has('users:manage')")
    public UserImportService.JobDto get(@PathVariable UUID id) {
        return service.get(id);
    }

    /** El informe por fila ({@code linea;correo;usuario;resultado;motivo}) en el idioma de quien lanzó la carga. */
    @GetMapping("/{id}/report")
    @PreAuthorize("@perm.has('users:manage')")
    public ResponseEntity<byte[]> report(@PathVariable UUID id) {
        UserImportService.Report report = service.report(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(report.filename()).build().toString())
                .body(report.content());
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
