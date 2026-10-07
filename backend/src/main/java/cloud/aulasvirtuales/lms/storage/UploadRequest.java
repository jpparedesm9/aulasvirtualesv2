package cloud.aulasvirtuales.lms.storage;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record UploadRequest(@NotBlank(message = "{validation.required}") String filename,
                            @NotBlank(message = "{validation.required}") String contentType,
                            @Min(1) @Max(1_073_741_824L) long sizeBytes,
                            @NotNull Visibility visibility) {
    public enum Visibility { PUBLIC, PRIVATE }
}
