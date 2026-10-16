package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.EventService;
import cloud.aulasvirtuales.lms.calendar.internal.EventStore;
import cloud.aulasvirtuales.lms.calendar.internal.EventUploadService;
import cloud.aulasvirtuales.lms.calendar.internal.IcsWriter;
import cloud.aulasvirtuales.lms.calendar.internal.EventViews.EventView;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Eventos del calendario: de curso (quien edita el curso) y de institución (`event:manage`). Las reglas viven en el servicio. */
@RestController
@PreAuthorize("hasRole('USER')")
public class EventController {
    private final EventService events; private final EventUploadService uploads; private final TenantLookup tenants;
    public EventController(EventService events, EventUploadService uploads, TenantLookup tenants) {
        this.events = events; this.uploads = uploads; this.tenants = tenants;
    }

    @PostMapping("/api/tenant/courses/{courseId}/events")
    public ResponseEntity<EventView> createInCourse(@PathVariable UUID courseId, @Valid @RequestBody EventRequests.Create body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(events.create(body.toSpec(courseId)));
    }
    @PostMapping("/api/tenant/events")
    public ResponseEntity<EventView> createInInstitution(@Valid @RequestBody EventRequests.Create body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(events.create(body.toSpec(null)));
    }
    /** Ticket de subida de la portada (lleva una URL firmada: nunca se cachea). */
    @PostMapping("/api/tenant/events/cover")
    public ResponseEntity<UploadTicket> requestCover(@Valid @RequestBody EventRequests.CoverUpload body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(uploads.requestUpload(body.courseId(), body.filename(), body.contentType(), body.sizeBytes()));
    }
    @PostMapping("/api/tenant/events/cover/{assetId}/complete")
    public ResponseEntity<AssetView> completeCover(@PathVariable UUID assetId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(uploads.complete(assetId));
    }
    @GetMapping("/api/tenant/events/{id}")
    public ResponseEntity<EventView> get(@PathVariable UUID id) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(events.get(id)); }
    @PatchMapping("/api/tenant/events/{id}")
    public ResponseEntity<EventView> update(@PathVariable UUID id, @RequestParam(defaultValue = "THIS") String scope,
                                            @Valid @RequestBody EventRequests.Update body) {
        EventService.Scope s = EventService.Scope.parse(scope);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(events.update(id, body.toSpec(), s));
    }
    @DeleteMapping("/api/tenant/events/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id, @RequestParam(defaultValue = "THIS") String scope) {
        events.delete(id, EventService.Scope.parse(scope));
        return ResponseEntity.noContent().build();
    }

    /**
     * Descarga `.ics` (se importa en Google Calendar, Outlook o Apple Calendar). 404 si el evento no existe o el usuario no puede verlo.
     * `scope=ALL` baja las ocurrencias futuras de la serie en un solo archivo; por defecto, solo ese evento.
     */
    @GetMapping(path = "/api/tenant/events/{id:[0-9a-fA-F-]{36}}.ics", produces = "text/calendar")
    public ResponseEntity<String> ics(@PathVariable UUID id, @RequestParam(defaultValue = "THIS") String scope) {
        EventService.Scope s = EventService.Scope.parse(scope);
        EventStore.Row e = events.require(id);
        String host = tenants.require().primaryHostname();
        String body; String filename;
        if (s == EventService.Scope.ALL && e.seriesId() != null) {
            body = IcsWriter.writeAll(events.seriesForIcs(id), host, row -> "https://" + host + link(row));
            filename = "serie-" + e.seriesId() + ".ics";
        } else {
            body = IcsWriter.write(e, host, "https://" + host + link(e));
            filename = "evento-" + e.id() + ".ics";
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("text/calendar;charset=utf-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString()).body(body);
    }

    private static String link(EventStore.Row e) {
        return e.courseId() == null ? "/calendar?evento=" + e.id() : "/courses/" + e.courseId() + "?tab=calendar&evento=" + e.id();
    }
}
