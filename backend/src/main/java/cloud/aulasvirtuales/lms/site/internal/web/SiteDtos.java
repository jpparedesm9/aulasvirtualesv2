package cloud.aulasvirtuales.lms.site.internal.web;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Cuerpos y respuestas de la administración de la portada. */
public final class SiteDtos {
    private SiteDtos() { }

    public record SaveDraftRequest(@NotNull Integer expectedVersion, @NotNull JsonNode content) { }

    public record DraftSaved(int draftVersion) { }

    public record PublishRequest(@Size(max = 200) String note) { }

    public record SettingsRequest(@NotNull Boolean showToSignedIn) { }

    public record HomeView(JsonNode draft, int draftVersion, int publishedVersion, Instant publishedAt, boolean dirty, boolean showToSignedIn) { }

    public record RevisionSummary(UUID id, int version, String note, Instant createdAt, UUID createdBy) { }

    public record RevisionContent(JsonNode content) { }
}
