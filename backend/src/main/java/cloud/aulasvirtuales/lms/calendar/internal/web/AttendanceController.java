package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.AttendanceService;
import cloud.aulasvirtuales.lms.calendar.internal.EventService;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.Attendees;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Asistencia a un evento: responder o retirar la respuesta (esta ocurrencia o también las siguientes) y la lista para quien lo edita. */
@RestController
@PreAuthorize("hasRole('USER')")
public class AttendanceController {
    public record AttendanceBody(@NotBlank(message = "{validation.required}") String status) { }

    private final AttendanceService attendance;
    public AttendanceController(AttendanceService attendance) { this.attendance = attendance; }

    @PutMapping("/api/tenant/events/{id}/attendance")
    public ResponseEntity<EventView> respond(@PathVariable UUID id, @RequestParam(defaultValue = "THIS") String scope,
                                             @Valid @RequestBody AttendanceBody body) {
        EventService.Scope s = EventService.Scope.parse(scope);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(attendance.respond(id, AttendanceService.Status.parse(body.status()), s));
    }

    @DeleteMapping("/api/tenant/events/{id}/attendance")
    public ResponseEntity<Void> withdraw(@PathVariable UUID id, @RequestParam(defaultValue = "THIS") String scope) {
        attendance.withdraw(id, EventService.Scope.parse(scope));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/tenant/events/{id}/attendees")
    public ResponseEntity<Attendees> attendees(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(attendance.attendees(id));
    }
}
