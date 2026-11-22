package cloud.aulasvirtuales.lms.storage;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Class: UploadRequest
 *
 * Solicitud de subida directa a S3/R2. {@code purpose} nulo equivale a {@link AssetPurpose#BRANDING} (compatibilidad con los
 * clientes anteriores al material de curso); {@link #purposeOrDefault()} aplica ese valor.
 */
public record UploadRequest(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                            @NotBlank(message = "{validation.required}") String contentType,
                            @Min(1) long sizeBytes,
                            @NotNull Visibility visibility,
                            AssetPurpose purpose) {
    public enum Visibility { PUBLIC, PRIVATE }

    public UploadRequest(String filename, String contentType, long sizeBytes, Visibility visibility) {
        this(filename, contentType, sizeBytes, visibility, null);
    }

    public AssetPurpose purposeOrDefault() { return purpose == null ? AssetPurpose.BRANDING : purpose; }
}
