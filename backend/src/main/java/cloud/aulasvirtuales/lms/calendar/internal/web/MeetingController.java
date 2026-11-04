package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.MeetingService;
import cloud.aulasvirtuales.lms.calendar.internal.MeetingService.MeetingJoin;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Entrada a la reunión en la plataforma de un evento. La respuesta lleva el token del participante: nunca se cachea ni se registra. */
@RestController
@PreAuthorize("hasRole('USER')")
public class MeetingController {
    private final MeetingService meetings;
    public MeetingController(MeetingService meetings) { this.meetings = meetings; }

    @PostMapping("/api/tenant/events/{id}/meeting/join")
    public ResponseEntity<MeetingJoin> join(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(meetings.join(id));
    }
}
