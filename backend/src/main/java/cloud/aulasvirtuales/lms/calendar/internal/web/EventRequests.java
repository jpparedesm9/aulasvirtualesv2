package cloud.aulasvirtuales.lms.calendar.internal.web;

import cloud.aulasvirtuales.lms.calendar.internal.EventService;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class EventRequests {
    private EventRequests() { }
    public record Create(@NotBlank(message = "{validation.required}") @Size(max = 200) String title, @Size(max = 5000) String description,
                         @NotNull Instant startsAt, @NotNull Integer durationMinutes, @NotBlank @Size(max = 64) String timezone,
                         @NotBlank String locationKind, @Size(max = 512) String locationUrl, @Size(max = 300) String locationAddress, UUID coverAssetId) {
        public EventService.Spec toSpec(UUID courseId) { return new EventService.Spec(courseId, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId); }
    }
    public record Update(@Size(max = 200) String title, @Size(max = 5000) String description, Instant startsAt, Integer durationMinutes,
                         @Size(max = 64) String timezone, String locationKind, @Size(max = 512) String locationUrl, @Size(max = 300) String locationAddress, UUID coverAssetId) {
        public EventService.Spec toSpec() { return new EventService.Spec(null, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId); }
    }
    /** Ticket de la portada: {@code courseId} nulo = evento de institución. */
    public record CoverUpload(UUID courseId, @NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                              @NotBlank(message = "{validation.required}") @Size(max = 255) String contentType, @Min(1) long sizeBytes) { }
}
