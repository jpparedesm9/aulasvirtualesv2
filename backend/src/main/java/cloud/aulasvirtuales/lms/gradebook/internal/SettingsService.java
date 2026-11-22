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
 * Escala y nota mínima de un curso sobre el esquema de la institución (spec frente E §4: «un curso puede cambiar escala y nota mínima
 * si la institución lo permite»). El ajuste vive en la raíz del libro; nulo = hereda. {@link #effectiveScheme} es lo que debe usar quien
 * muestre notas de un curso.
 */
@Service
public class SettingsService {

    /**
     * {@code scale} y {@code passing}: el ajuste del curso (nulo = hereda); {@code effective*}: lo que rige; {@code institution*}: lo que se
     * hereda (para mostrarlo junto al ajuste, aunque el curso tenga uno propio); {@code version}: la de la raíz.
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
     * Esquema que rige en el curso: el de la institución con la escala y la nota mínima del curso encima (si la institución sigue
     * permitiéndolo). Con otra escala las equivalencias cualitativas de la institución no valen y se quitan; sin nota mínima propia, rige
     * la de la institución en su escala o la de por defecto de la nueva escala. No escribe y no exige usuario.
     */
    @Transactional(readOnly = true)
    public GradingScheme effectiveScheme(UUID courseId) {
        return combine(schemes.current(), store.rootSettings(courseId));
    }

    /** {@link #effectiveScheme} de varios cursos: el esquema de la institución y las raíces se leen una vez. */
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

    /** Permiso (403), periodo cerrado (409), institución que no deja cambiarlo (409), versión (409) y valores (422). */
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
     * Una nota mínima propia por encima de la escala que rige no se aplica: se ignora y rige la que tocaría sin ella (la de la institución
     * en su escala, o la de por defecto de la escala del curso). Pasa cuando el curso cambió solo la nota mínima y la institución bajó
     * después su escala (de 100 a 10 con 60 guardado): nadie alcanzaría nunca la nota. No se recorta a la escala porque «10 sobre 10» no
     * es lo que nadie eligió; el ajuste guardado se sigue mostrando ({@code SettingsView.passing}) para que el docente lo corrija.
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
