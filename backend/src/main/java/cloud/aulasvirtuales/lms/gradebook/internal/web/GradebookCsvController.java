package cloud.aulasvirtuales.lms.gradebook.internal.web;

import cloud.aulasvirtuales.lms.gradebook.internal.GradebookCsv;
import cloud.aulasvirtuales.lms.gradebook.internal.GradebookCsv.Export;
import cloud.aulasvirtuales.lms.gradebook.internal.GradebookCsv.ImportResult;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * El libro de un curso en CSV: exportar ({@code assignment:grade} o {@code grades:viewall}, solo las filas que ve quien exporta) e
 * importar notas manuales y cualitativas con vista previa ({@code assignment:grade}). El cuerpo de la importación es el archivo tal cual
 * ({@code text/csv}, {@code text/plain}, o como lo etiquete el navegador: {@code application/vnd.ms-excel} u
 * {@code application/octet-stream}; siempre se lee como texto CSV en UTF-8, Ruling 36), leído con tope de bytes. Permisos, límites y reglas los decide {@link GradebookCsv}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/gradebook")
@PreAuthorize("hasRole('USER')")
public class GradebookCsvController {

    private static final MediaType CSV = MediaType.parseMediaType("text/csv;charset=UTF-8");
    /** El tipo que da el navegador a un {@code .csv} en Windows con Excel instalado (Ruling 36); se lee igual, como texto CSV. */
    private static final String EXCEL = "application/vnd.ms-excel";

    private final GradebookCsv csv;

    public GradebookCsvController(GradebookCsv csv) { this.csv = csv; }

    /** {@code view}: {@code official} (por defecto) o {@code full}; {@code group}: ausente, {@code none} o un paralelo. */
    @GetMapping("/export.csv")
    public ResponseEntity<byte[]> export(@PathVariable UUID courseId, @RequestParam(required = false) String view,
                                         @RequestParam(required = false) String group) {
        Export export = csv.export(courseId, view, group);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(export.filename()).build().toString())
                .body(export.content());
    }

    /** Lo que pasaría con cada fila y cada celda, y las columnas ignoradas. No escribe nada. */
    @PostMapping(value = "/import/preview", consumes = {"text/csv", MediaType.TEXT_PLAIN_VALUE, EXCEL, MediaType.APPLICATION_OCTET_STREAM_VALUE})
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = {
            @Content(mediaType = "text/csv", schema = @Schema(type = "string")),
            @Content(mediaType = MediaType.TEXT_PLAIN_VALUE, schema = @Schema(type = "string")),
            @Content(mediaType = EXCEL, schema = @Schema(type = "string")),
            @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE, schema = @Schema(type = "string", format = "binary"))})
    public ResponseEntity<ImportResult> preview(@PathVariable UUID courseId, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(csv.preview(courseId, readBody(request)));
    }

    /** Aplica las filas sin problemas; 422 {@code IMPORT_FILE_INVALID} si el archivo no se puede leer o ninguna fila es válida. */
    @PostMapping(value = "/import", consumes = {"text/csv", MediaType.TEXT_PLAIN_VALUE, EXCEL, MediaType.APPLICATION_OCTET_STREAM_VALUE})
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = {
            @Content(mediaType = "text/csv", schema = @Schema(type = "string")),
            @Content(mediaType = MediaType.TEXT_PLAIN_VALUE, schema = @Schema(type = "string")),
            @Content(mediaType = EXCEL, schema = @Schema(type = "string")),
            @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE, schema = @Schema(type = "string", format = "binary"))})
    public ResponseEntity<ImportResult> apply(@PathVariable UUID courseId, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(csv.apply(courseId, readBody(request)));
    }

    /**
     * Los bytes del cuerpo: un Content-Length mayor que {@link GradebookCsv#MAX_BYTES} se rechaza ({@code too-large}) sin leer nada, como
     * {@code ImportBodyLimitAdvice} de las matrículas; sin él (o si miente) se leen como mucho {@code MAX_BYTES + 1} bytes y el servicio
     * rechaza lo que pasa del tope.
     */
    private static byte[] readBody(HttpServletRequest request) {
        if (request.getContentLengthLong() > GradebookCsv.MAX_BYTES) throw GradebookCsv.fileInvalid("too-large");
        try {
            return request.getInputStream().readNBytes(GradebookCsv.MAX_BYTES + 1);
        } catch (IOException e) {
            throw new HttpMessageNotReadableException("I/O error while reading input message", e, new ServletServerHttpRequest(request));
        }
    }
}
