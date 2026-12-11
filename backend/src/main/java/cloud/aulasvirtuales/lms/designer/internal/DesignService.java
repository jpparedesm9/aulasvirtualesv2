package cloud.aulasvirtuales.lms.designer.internal;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.designer.internal.DesignDraftStore.Row;
import cloud.aulasvirtuales.lms.designer.internal.DesignViews.Brief;
import cloud.aulasvirtuales.lms.designer.internal.DesignViews.DesignView;
import cloud.aulasvirtuales.lms.designer.internal.web.DesignRequests.SaveDesign;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Class: DesignService
 *
 * Reading and saving the design draft of a unit (spec §5.3, §5.5 and §5.7). A unit without a draft reads as the defaults, with the
 * duration, level, language and tone inherited from the latest saved draft of the same course; the objective, the blocks and the
 * sources are never inherited. It has no transaction of its own: each store call runs in its own.
 */
@Service
public class DesignService {

    /** Allowed durations, in weeks. */
    static final Set<Integer> DURATIONS = Set.of(1, 2, 3, 4, 6, 8);
    static final Set<String> LANGUAGES = Set.of("es", "en");
    static final Set<String> TONES = Set.of("WARM", "FORMAL", "MOTIVATING");
    /** The five blocks of a unit, in their canonical order. */
    static final List<String> BLOCKS = List.of("RESOURCES", "ACTIVITIES", "ASSESSMENT", "PROJECT", "LIVE");
    static final int OBJECTIVE_MAX = 2000;
    static final int LEVEL_MAX = 60;

    /** The table defaults of §5.3, used when the course has no saved draft to inherit from. */
    static final Brief DEFAULTS = new Brief("", 2, "", "es", "WARM", BLOCKS);

    private final DesignAccess access;
    private final DesignDraftStore store;
    private final AiReadiness ai;

    public DesignService(DesignAccess access, DesignDraftStore store, AiReadiness ai) {
        this.access = access;
        this.store = store;
        this.ai = ai;
    }

    /**
     * Function: get
     *
     * The unit's draft as the current user may read it.
     *
     * Parameters:
     *
     *    sectionId - The unit.
     *
     * Returns:
     *
     *    The saved draft, or, without a row, the defaults with inherited values and {@code saved = false}.
     *
     * Throws:
     *
     *    DomainException - see {@link DesignAccess#require}.
     */
    public DesignView get(UUID sectionId) {
        CourseView course = access.require(sectionId, false);
        return view(sectionId, course.id());
    }

    /**
     * Function: save
     *
     * Creates or replaces the six fields of the unit's draft and marks it as saved. The objective and the level are trimmed; an
     * objective made only of spaces is saved empty.
     *
     * Parameters:
     *
     *    sectionId - The unit.
     *    body      - The six fields.
     *
     * Returns:
     *
     *    The draft as saved.
     *
     * Throws:
     *
     *    DomainException - {@code VALIDATION} (422) with the offending {@code field} for a value out of the allowed sets or lengths,
     *    and the errors of {@link DesignAccess#require} (with {@code write}).
     */
    public DesignView save(UUID sectionId, SaveDesign body) {
        CourseView course = access.require(sectionId, true);
        Brief brief = validated(body);
        store.upsertBrief(sectionId, course.id(), brief, AuthenticatedPrincipal.current().userId());
        return view(sectionId, course.id());
    }

    /**
     * Function: initialBrief
     *
     * What a unit of the course without a draft starts with: the duration, level, language and tone of the latest saved draft of the
     * course (or the table defaults), with an empty objective and all five blocks. Also used to create a row that is not saved yet.
     *
     * Parameters:
     *
     *    courseId - The unit's course.
     */
    public Brief initialBrief(UUID courseId) {
        return store.latestSavedBrief(courseId)
                .map(b -> new Brief("", b.durationWeeks(), b.level(), b.language(), b.tone(), BLOCKS))
                .orElse(DEFAULTS);
    }

    private DesignView view(UUID sectionId, UUID courseId) {
        Optional<Row> row = store.find(sectionId);
        Brief brief = row.map(Row::brief).orElseGet(() -> initialBrief(courseId));
        return new DesignView(sectionId, courseId, row.map(Row::saved).orElse(false), brief, store.sources(sectionId),
                store.levelsOfSavedBriefs(courseId), ai.current(), row.map(Row::updatedAt).orElse(null));
    }

    private static Brief validated(SaveDesign body) {
        String objective = body.objective().strip();
        String level = body.level().strip();
        if (objective.length() > OBJECTIVE_MAX) throw invalid("objective");
        if (!DURATIONS.contains(body.durationWeeks())) throw invalid("durationWeeks");
        if (level.length() > LEVEL_MAX) throw invalid("level");
        if (!LANGUAGES.contains(body.language())) throw invalid("language");
        if (!TONES.contains(body.tone())) throw invalid("tone");
        if (body.blocks().isEmpty() || !BLOCKS.containsAll(body.blocks())) throw invalid("blocks");
        List<String> blocks = BLOCKS.stream().filter(body.blocks()::contains).toList();
        return new Brief(objective, body.durationWeeks(), level, body.language(), body.tone(), blocks);
    }

    private static DomainException invalid(String field) {
        return new DomainException(ErrorCode.VALIDATION).withProperty("field", field);
    }
}
