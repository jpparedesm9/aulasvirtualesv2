package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class MaterialRequests {
    private MaterialRequests() { }

    public record CreateSection(@NotBlank(message = "{validation.required}") @Size(max = 255) String title, @Size(max = 5000) String summary) { }

    public record PatchSection(@Size(min = 1, max = 255) String title, @Size(max = 5000) String summary) { }

    public record MoveSection(@NotNull @Min(0) Integer position) { }

    /**
     * LINK y VIDEO (YouTube) usan {@code url}; FILE usa {@code assetId} (de un ticket de subida); PAGE llega en la fase 3. {@code block}:
     * apartado de la unidad, opcional (nulo ⇒ RESOURCES).
     */
    public record CreateItem(@NotNull ItemKind kind, @Size(max = 255) String title, @Size(max = 2048) String url, UUID assetId,
                             ItemBlock block) { }

    public record PatchItem(@Size(min = 1, max = 255) String title, @Size(max = 2048) String url) { }

    /** {@code block} nulo = el ítem conserva su apartado. */
    public record MoveItem(@NotNull UUID sectionId, @NotNull @Min(0) Integer position, ItemBlock block) { }

    /** {@code publishAt} solo para SCHEDULED (futuro); se ignora en los demás estados. */
    public record SetPublication(@NotNull PublicationStatus status, Instant publishAt) { }

    public record SetPublishWhenReady(@NotNull Boolean enabled) { }

    public record SetRequiredForCertificate(@NotNull Boolean required) { }

    public record RequestUpload(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                                @NotBlank(message = "{validation.required}") @Size(max = 255) String contentType,
                                @Min(1) long sizeBytes) { }

    /** «Completar» una subida S3: duración leída en el navegador (`mvhd` o sonda), opcional; el objeto real se sigue comprobando con HEAD. */
    public record CompleteVideoUpload(@Min(1) @Max(86_400) Integer durationSeconds) { }

    /** Pedir la transcripción: {@code reanalyze} solo sale de «Volver a transcribir»; ausente o nulo = false. El cuerpo entero es opcional. */
    public record RequestKnowledge(Boolean reanalyze) { }

    /** Informe de una reproducción S3 medido por el reproductor nativo (spec 2026-10-14 §3.3). */
    public record PlaybackReport(@Min(0) @Max(600_000) int startupMs, @Min(0) @Max(1000) int stalls, @Min(0) @Max(86_400) int playedSeconds) { }

    /**
     * Subida de vídeo: solo metadatos; el archivo va directo del navegador al proveedor (S3, Bunny por TUS o el servicio de vídeo).
     * {@code durationSeconds} (opcional, si el navegador la conoce) solo la usa VIDEO_SERVICE al crear el vídeo remoto. {@code block}:
     * apartado de la unidad, opcional (nulo ⇒ RESOURCES).
     */
    public record CreateVideoUpload(@NotNull UUID sectionId,
                                    @Size(max = 255) String title,
                                    @NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                                    @Min(1) long sizeBytes,
                                    @NotBlank(message = "{validation.required}") @Pattern(regexp = "^(?i:video)/[A-Za-z0-9.+-]{1,100}(\\s*;[^\\r\\n]{0,200})?$") String contentType,
                                    @Min(1) @Max(86_400) Integer durationSeconds,
                                    ItemBlock block) { }
}
