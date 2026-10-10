package cloud.aulasvirtuales.lms.site.internal.web;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Cuerpos y respuestas de la administración de la portada. */
public final class SiteDtos {
    private SiteDtos() { }

    public record SaveDraftRequest(@NotNull Integer expectedVersion, @NotNull JsonNode content) { }

    public record ImageUploadRequest(@NotBlank @Size(max = 255) String filename, @NotBlank String contentType, @Min(1) long sizeBytes) { }

    public record DraftSaved(int draftVersion) { }

    /** {@code expectedVersion}: opcional; si viene, versión del borrador que la persona estaba viendo (409 si ya no coincide). */
    public record PublishRequest(@Size(max = 200) String note, Long expectedVersion) { }

    /** Cuerpo opcional de descartar y restaurar; {@code expectedVersion} como en {@link PublishRequest}. */
    public record VersionGuardRequest(Long expectedVersion) { }

    public record SettingsRequest(@NotNull Boolean showToSignedIn) { }

    public record HomeView(JsonNode draft, int draftVersion, int publishedVersion, Instant publishedAt, boolean dirty, boolean showToSignedIn,
                           Map<String, String> assets) { }

    public record RevisionSummary(UUID id, int version, String note, Instant createdAt, UUID createdBy) { }

    public record RevisionContent(JsonNode content) { }

    public record MaintenanceRequest(@NotNull Boolean enabled, Map<String, String> title, Map<String, String> message, Instant startsAt, Instant endsAt,
                                     Boolean showEndsAt) { }

    public record MaintenanceView(boolean enabled, Map<String, String> title, Map<String, String> message, Instant startsAt, Instant endsAt,
                                  boolean showEndsAt, boolean platformHold, String platformHoldMessage, boolean active) { }

    /** {@code window}: ventana cruda para que el frontend recalcule {@code active} con el reloj actual (su caché dura 60 s). */
    public record PublicMaintenance(boolean active, String title, String message, Instant endsAt, MaintenanceWindow window) { }

    public record MaintenanceWindow(boolean hold, boolean enabled, Instant startsAt, Instant endsAt) { }

    public record PlatformHoldRequest(@NotNull Boolean hold, String message) { }

    public record PlatformHoldView(boolean hold, String message) { }
}
