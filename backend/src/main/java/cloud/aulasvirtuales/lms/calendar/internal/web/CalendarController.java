package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.CalendarQueryService;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Consultas del calendario: por rango (todas mis fuentes o un curso) y los próximos de un curso. Un `from`/`to` no ISO es 400 de Spring. */
@RestController
@PreAuthorize("hasRole('USER')")
public class CalendarController {
    private final CalendarQueryService queries;
    public CalendarController(CalendarQueryService queries) { this.queries = queries; }

    @GetMapping("/api/tenant/calendar")
    public ResponseEntity<CalendarQueryService.Page> range(@RequestParam Instant from, @RequestParam Instant to,
                                                           @RequestParam(required = false) UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(queries.range(from, to, courseId));
    }

    @GetMapping("/api/tenant/courses/{courseId}/calendar/upcoming")
    public ResponseEntity<CalendarQueryService.Page> upcoming(@PathVariable UUID courseId, @RequestParam(defaultValue = "3") int limit) {
        if (limit < 1 || limit > 10) throw new DomainException(ErrorCode.CALENDAR_RANGE_INVALID);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(queries.upcoming(courseId, limit));
    }
}
