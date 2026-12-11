package cloud.aulasvirtuales.lms.designer.internal.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Class: DesignRequests
 *
 * Request bodies of the draft routes. They only check the shape; the allowed values and the exact lengths (after trimming) are
 * checked by {@code DesignService}.
 */
public final class DesignRequests {

    private DesignRequests() { }

    /**
     * Class: SaveDesign
     *
     * The six fields of the draft as the teacher left them in the form.
     */
    public record SaveDesign(@NotNull String objective, int durationWeeks, @NotNull String level, @NotNull String language,
                             @NotNull String tone, @NotNull @Size(max = 5) List<@NotNull String> blocks) { }

    /**
     * Class: AddSource
     *
     * A pasted-text source: its title and its text.
     */
    public record AddSource(@NotBlank @Size(max = 120) String title, @NotBlank @Size(max = 20000) String body) { }
}
