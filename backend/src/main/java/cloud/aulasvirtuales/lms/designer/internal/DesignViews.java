package cloud.aulasvirtuales.lms.designer.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Class: DesignViews
 *
 * What the draft API returns (spec §5.7): the six fields of the description, the sources (title and word count, never their text),
 * the level suggestions of the course and the AI state.
 */
public final class DesignViews {

    private DesignViews() { }

    /**
     * Class: Brief
     *
     * The six fields the teacher fills in: objective, duration in weeks, free-text level, language ({@code es}/{@code en}), tone
     * ({@code WARM}/{@code FORMAL}/{@code MOTIVATING}) and the blocks to prepare.
     */
    public record Brief(String objective, int durationWeeks, String level, String language, String tone, List<String> blocks) {
        public Brief {
            blocks = List.copyOf(blocks);
        }
    }

    /**
     * Class: SourceView
     *
     * A source of the draft without its text: kind, title and number of words.
     */
    public record SourceView(UUID id, String kind, String title, int words) { }

    /**
     * Class: DesignView
     *
     * The draft of a unit. {@code saved} tells whether the teacher saved it at least once; {@code updatedAt} is null when the unit has
     * no draft row yet.
     */
    public record DesignView(UUID sectionId, UUID courseId, boolean saved, Brief brief, List<SourceView> sources,
                             List<String> levelSuggestions, AiReadiness.State ai, Instant updatedAt) { }
}
