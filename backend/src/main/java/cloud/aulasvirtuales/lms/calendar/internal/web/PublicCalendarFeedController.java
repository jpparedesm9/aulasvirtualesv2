package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.FeedService;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * El feed público del calendario ({@code webcal://} / {@code https://<institución>/api/public/calendar/feed/<token>.ics}): sin sesión, el
 * token es la credencial y la institución sale del host. Cualquier fallo del token es el mismo 404. El token nunca se registra ni vuelve en
 * un error: los problemas de esta ruta llevan un {@code instance} fijo (Spring pondría la ruta, con el token) y nada aquí la registra.
 */
@RestController
public class PublicCalendarFeedController {
    static final String PREFIX = "/api/public/calendar/feed";
    /** Los clientes de calendario refrescan cada pocas horas; 15 minutos y solo en la caché del cliente (el feed es de una persona). */
    private static final String CACHE = "private, max-age=900";
    private static final MediaType CALENDAR = MediaType.parseMediaType("text/calendar;charset=utf-8");
    private static final Logger log = LoggerFactory.getLogger(PublicCalendarFeedController.class);

    private final FeedService feed; private final ProblemAdvice problems;
    public PublicCalendarFeedController(FeedService feed, ProblemAdvice problems) { this.feed = feed; this.problems = problems; }

    @GetMapping(PREFIX + "/{file}")
    public ResponseEntity<?> feed(@PathVariable String file) {
        if (!file.endsWith(".ics")) return notFound();
        return feed.render(file.substring(0, file.length() - ".ics".length()))
                .<ResponseEntity<?>>map(body -> ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, CACHE)
                        .contentType(CALENDAR).body(body))
                .orElseGet(this::notFound);
    }

    /** Otra ruta bajo el prefijo u otro método: el mismo 404 (sin esto, el 404/405 de Spring devolvería la ruta con el token). */
    @RequestMapping(PREFIX + "/**")
    public ResponseEntity<?> other() { return notFound(); }

    /** Un fallo inesperado: se registra sin la ruta y el 500 no la devuelve. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> failed(Exception ex) {
        log.error("Calendar feed failed", ex);
        return problem(ErrorCode.INTERNAL_ERROR);
    }

    private ResponseEntity<?> notFound() { return problem(ErrorCode.NOT_FOUND); }

    private ResponseEntity<?> problem(ErrorCode code) {
        ProblemDetail pd = problems.problem(code);
        pd.setInstance(URI.create(PREFIX));
        return ResponseEntity.status(code.status()).cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(pd);
    }
}
