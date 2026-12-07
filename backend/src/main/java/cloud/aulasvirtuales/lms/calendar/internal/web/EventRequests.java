package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.EventService;
import cloud.aulasvirtuales.lms.calendar.internal.Recurrence;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class EventRequests {
    private EventRequests() { }
    /** {@code meetingProvider}: nulo = sin reunión de la plataforma; {@code PLATFORM} = el proveedor vigente de la institución; {@code REALTIMEKIT} o {@code NEXORA} lo fijan. */
    public record Create(@NotBlank(message = "{validation.required}") @Size(max = 200) String title, @Size(max = 5000) String description,
                         @NotNull Instant startsAt, @NotNull Integer durationMinutes, @NotBlank @Size(max = 64) String timezone,
                         @NotBlank String locationKind, @Size(max = 512) String locationUrl, @Size(max = 300) String locationAddress, UUID coverAssetId,
                         RecurrenceBody recurrence, AudienceBody audience, @Size(max = 32) String meetingProvider, SectionBody section) {
        public EventService.Spec toSpec(UUID courseId) {
            return new EventService.Spec(courseId, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId,
                    recurrence == null ? null : recurrence.toRecurrence(), audience == null ? null : audience.toChange(), meetingProvider,
                    section == null ? null : section.toChange());
        }
    }
    /** {@code meetingProvider}: nulo = sin cambio; vacío = quitar la reunión de la plataforma; {@code PLATFORM} = el proveedor vigente (un evento que ya tiene uno lo conserva); {@code REALTIMEKIT} o {@code NEXORA}. */
    public record Update(@Size(max = 200) String title, @Size(max = 5000) String description, Instant startsAt, Integer durationMinutes,
                         @Size(max = 64) String timezone, String locationKind, @Size(max = 512) String locationUrl, @Size(max = 300) String locationAddress, UUID coverAssetId,
                         RecurrenceBody recurrence, AudienceBody audience,
                         @Size(max = 32) String meetingProvider, SectionBody section) {
        public EventService.Spec toSpec() {
            return new EventService.Spec(null, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId,
                    recurrence == null ? null : recurrence.toRecurrence(), audience == null ? null : audience.toChange(), meetingProvider,
                    section == null ? null : section.toChange());
        }
    }
    /**
     * A quién se limita el evento, la audiencia completa: {@code cohortId} nulo = sin cohorte, {@code groupId} nulo = sin paralelo (a lo
     * sumo uno de los dos; los dos a la vez es 422). Ausente del cuerpo: sin audiencia limitada al crear y sin cambio al editar
     * ({@code {"audience":{"cohortId":null,"groupId":null}}} la quita). Presente, reemplaza a la anterior: para pasar de la cohorte al
     * paralelo se envía {@code "cohortId":null} con el {@code groupId}.
     */
    public record AudienceBody(UUID cohortId, UUID groupId) {
        public EventService.AudienceChange toChange() { return new EventService.AudienceChange(cohortId, groupId); }
    }
    /**
     * La unidad (sección del curso) del evento: {@code sectionId} nulo = sin unidad. Ausente del cuerpo: sin unidad al crear y sin cambio al
     * editar ({@code {"section":{"sectionId":null}}} la quita).
     */
    public record SectionBody(UUID sectionId) {
        public EventService.SectionChange toChange() { return new EventService.SectionChange(sectionId); }
    }
    /** Regla de repetición tal como llega; {@link #toRecurrence()} la pasa a {@link Recurrence} (la semántica la valida el generador). */
    public record RecurrenceBody(String freq, Integer interval, List<String> weekdays, LocalDate until, Integer count) {
        public Recurrence toRecurrence() {
            Recurrence.Freq f;
            try { f = Recurrence.Freq.valueOf(freq); } catch (RuntimeException e) { throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID); }
            if (interval == null) throw new DomainException(ErrorCode.EVENT_RECURRENCE_INVALID);
            return new Recurrence(f, interval, Recurrence.parseDays(weekdays), until, count);
        }
    }
    /** Ticket de la portada: {@code courseId} nulo = evento de institución. */
    public record CoverUpload(UUID courseId, @NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                              @NotBlank(message = "{validation.required}") @Size(max = 255) String contentType, @Min(1) long sizeBytes) { }
}
