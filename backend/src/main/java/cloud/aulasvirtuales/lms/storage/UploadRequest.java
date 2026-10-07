package cloud.aulasvirtuales.lms.storage;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record UploadRequest(@NotBlank(message = "{validation.required}") @Size(max = 255) String filename,
                            @NotBlank(message = "{validation.required}") String contentType,
                            @Min(1) long sizeBytes,
                            @NotNull Visibility visibility) {
    public enum Visibility { PUBLIC, PRIVATE }
}
