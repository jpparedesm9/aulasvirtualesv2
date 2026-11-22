package cloud.aulasvirtuales.lms.gradebook.internal;

import static cloud.aulasvirtuales.lms.gradebook.internal.ValidationErrors.invalid;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.gradebook.GradingScheme;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.RootSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: SettingsService
 *
 * Scale and minimum passing grade of a course on top of the institution's scheme (spec front E §4: "a course can change scale and
 * minimum grade if the institution allows it"). The setting lives at the root of the gradebook; null = inherit.
 * {@link #effectiveScheme} is what anyone showing the grades of a course must use.
 */
@Service
public class SettingsService {

    /**
     * {@code scale} and {@code passing}: the course setting (null = inherit); {@code effective*}: what applies; {@code institution*}: what
     * is inherited (to show it next to the setting, even if the course has its own); {@code version}: the root's.
     */
    public record SettingsView(Integer scale, BigDecimal passing, int effectiveScale, BigDecimal effectivePassing, int institutionScale,
                               BigDecimal institutionPassing, boolean courseMayOverride, long version) { }

    public record SettingsInput(Integer scale, BigDecimal passing, Long version) { }

    private final Courses courses;
    private final Permissions permissions;
    private final StructureStore store;
    private final StructureService structure;
    private final SchemeStore schemes;

    public SettingsService(Courses courses, Permissions permissions, StructureStore store, StructureService structure, SchemeStore schemes) {
        this.courses = courses;
        this.permissions = permissions;
        this.store = store;
        this.structure = structure;
        this.schemes = schemes;
    }

    /**
     * Scheme that applies in the course: the institution's with the course's scale and minimum passing grade on top (if the
     * institution still allows it). With a different scale the institution's qualitative equivalences do not hold and are removed;
     * without its own minimum grade, the institution's applies in its scale, or the default of the new scale. It does not write and does
     * not require a user.
     */
    @Transactional(readOnly = true)
    public GradingScheme effectiveScheme(UUID courseId) {
        return combine(schemes.current(), store.rootSettings(courseId));
    }

    /** {@link #effectiveScheme} for several courses: the institution's scheme and the roots are read once. */
    @Transactional(readOnly = true)
    public Map<UUID, GradingScheme> effectiveSchemes(Collection<UUID> courseIds) {
        GradingScheme institution = schemes.current();
        Map<UUID, RootSettings> own = store.rootSettings(courseIds);
        Map<UUID, GradingScheme> out = new HashMap<>();
        for (UUID id : courseIds) out.put(id, combine(institution, own.get(id)));
        return out;
    }

    @Transactional(readOnly = true)
    public SettingsView settings(UUID courseId) {
        CourseView course = courses.require(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        long node = course.nodeId();
        if (!permissions.has(me, Capabilities.COURSE_UPDATE, node) && !permissions.has(me, Capabilities.GRADES_VIEWALL, node)
                && !permissions.has(me, Capabilities.ASSIGNMENT_GRADE, node)) {
            throw new DomainException(ErrorCode.FORBIDDEN);
        }
        return view(schemes.current(), store.rootSettings(courseId));
    }

    /** Permission (403), closed term (409), institution that does not allow changing it (409), version (409) and values (422). */
    @Transactional
    public SettingsView update(UUID courseId, SettingsInput in) {
        StructureService.Model m = structure.begin(courseId);
        GradingScheme institution = schemes.current();
        if ((in.scale() != null || in.passing() != null) && !institution.courseMayOverride()) {
            throw new DomainException(ErrorCode.GRADEBOOK_OVERRIDE_FORBIDDEN);
        }
        if (in.version() != null && in.version() != m.root.version()) throw new DomainException(ErrorCode.GRADEBOOK_CONFLICT);
        if (in.scale() != null && in.scale() != 10 && in.scale() != 100) throw invalid("scale", "invalid");
        int scale = in.scale() != null ? in.scale() : institution.scale();
        if (in.passing() != null) {
            if (in.passing().stripTrailingZeros().scale() > 2) throw invalid("passing", "invalid");
            if (in.passing().signum() <= 0 || in.passing().compareTo(BigDecimal.valueOf(scale)) > 0) throw invalid("passing", "out_of_scale");
        }
        store.updateRootSettings(m.root.id(), in.scale(), in.passing() == null ? null : in.passing().setScale(2));
        return view(institution, store.rootSettings(courseId));
    }

    /**
     * A course's own minimum grade above the scale in force does not apply: it is ignored and the one that would apply without it takes
     * over (the institution's in its scale, or the default of the course's scale). It happens when the course changed only the minimum
     * grade and the institution later lowered its scale (from 100 to 10 with 60 stored): nobody would ever reach the grade. It is not
     * clamped to the scale because "10 out of 10" is not what anyone chose; the stored setting is still shown
     * ({@code SettingsView.passing}) so the teacher can fix it.
     */
    private static GradingScheme combine(GradingScheme institution, RootSettings own) {
        if (own == null || !institution.courseMayOverride() || (own.scale() == null && own.passing() == null)) return institution;
        int scale = own.scale() != null ? own.scale() : institution.scale();
        boolean ownFits = own.passing() != null && own.passing().compareTo(BigDecimal.valueOf(scale)) <= 0;
        BigDecimal passing = ownFits ? own.passing()
                : scale == institution.scale() ? institution.passing() : GradingScheme.defaultPassing(scale);
        return new GradingScheme(scale, passing, institution.courseMayOverride(), scale == institution.scale() ? institution.bands() : List.of());
    }

    private static SettingsView view(GradingScheme institution, RootSettings own) {
        GradingScheme effective = combine(institution, own);
        return new SettingsView(own == null ? null : own.scale(), own == null ? null : own.passing(), effective.scale(), effective.passing(),
                institution.scale(), institution.passing(), institution.courseMayOverride(), own == null ? 0 : own.version());
    }
}
