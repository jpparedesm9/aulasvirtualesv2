package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.scorm.internal.ScormActivityStore.Config;
import cloud.aulasvirtuales.lms.scorm.internal.ScormViews.ActivityView;
import cloud.aulasvirtuales.lms.scorm.internal.ScormViews.Created;
import cloud.aulasvirtuales.lms.scorm.internal.ScormViews.Settings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Crear, leer y configurar la actividad SCORM (spec §8). Crear es UNA transacción: el ítem {@code SCORM} en borrador del material (por
 * defecto en «Recursos de aprendizaje») y su fila de configuración con los valores por defecto, como {@code QuizService.create}; sin
 * origen de contenido configurado se rechaza (409 {@code SCORM_UNAVAILABLE}). Leer es solo para el personal ({@code course:update} o
 * {@code assignment:grade}; el resto, 404: el estudiante tiene su propia vista). Crear y editar piden {@code course:update} (403) y un
 * curso que admita escrituras (409 {@code COURSE_READ_ONLY}). La validación junta todos los errores en un 422 {@code VALIDATION} con
 * {@code errors:[{field, reason}]} y no escribe nada.
 */
@Service
public class ScormService {

    static final int MAX_TITLE = 255;
    static final int MAX_ATTEMPTS = 10;
    static final BigDecimal MAX_POINTS = new BigDecimal("1000");

    /** Actividad nueva: título y, opcional, el apartado de la unidad (nulo: «Recursos de aprendizaje», {@code RESOURCES}). */
    public record CreateSpec(String title, String block) { }

    private final ScormAccess access;
    private final Materials materials;
    private final ScormActivityStore store;
    private final PackageStore packages;
    private final ScormViews views;
    private final ScormProperties props;

    ScormService(ScormAccess access, Materials materials, ScormActivityStore store, PackageStore packages, ScormViews views,
                 ScormProperties props) {
        this.access = access;
        this.materials = materials;
        this.store = store;
        this.packages = packages;
        this.views = views;
        this.props = props;
    }

    /** ¿Se puede usar SCORM en esta instalación (origen del contenido y clave de firma)? */
    public boolean available() {
        return props.available();
    }

    /** Crea la actividad en la sección (404 si no es del curso), en borrador y con los valores por defecto de la configuración. */
    @Transactional
    public Created create(UUID courseId, UUID sectionId, CreateSpec spec) {
        access.requireEdit(courseId).course().requireWritable();
        if (!props.available()) throw new DomainException(ErrorCode.SCORM_UNAVAILABLE);
        ScormInput in = new ScormInput(null);
        String title = title(spec == null ? null : spec.title(), in);
        ItemBlock block = null;
        if (spec != null && spec.block() != null) {
            try {
                block = ItemBlock.valueOf(spec.block());
            } catch (IllegalArgumentException e) {
                in.error("block", "invalid");
            }
        }
        in.throwIfInvalid();
        UUID itemId = materials.createActivityItem(courseId, sectionId, title, ItemKind.SCORM, block);
        store.insert(itemId);
        return new Created(itemId);
    }

    @Transactional(readOnly = true)
    public ActivityView get(UUID courseId, UUID itemId) {
        ScormAccess.Staff staff = access.requireStaff(courseId);
        Config c = config(courseId, itemId);
        ActivityItemView item = materials.activityItem(courseId, itemId, ItemKind.SCORM).orElseThrow(ScormInput::notFound);
        return new ActivityView(itemId, item.sectionId(), item.title(), item.status(), props.available(), Settings.of(c),
                packages.current(itemId).map(views::packageView).orElse(null),
                packages.pendingReplacement(itemId).map(views::packageView).orElse(null),
                store.attemptsCount(itemId), staff.canEdit(), staff.canGrade(), staff.course().readOnly());
    }

    /**
     * Edita el título y la configuración. Solo cambia lo que viene en el cuerpo; las fechas y los intentos admiten «sin valor» y se
     * quitan con {@code null}; los métodos, la nota máxima y el completado no ({@code required}). Apertura estrictamente antes del cierre,
     * mirando el resultado entero ({@code closeAt=beforeOpen}).
     */
    @Transactional
    public ActivityView update(UUID courseId, UUID itemId, JsonNode body) {
        access.requireEdit(courseId).course().requireWritable();
        ScormInput in = new ScormInput(body);
        if (!in.requireObject("body")) in.throwIfInvalid();
        String title = in.has("title") ? title(in.text("title"), in) : null;
        Instant open = in.instant("openAt");
        Instant close = in.instant("closeAt");
        Integer attempts = in.integer("maxAttempts", 1, MAX_ATTEMPTS);
        ScoreMethod score = in.required("scoreMethod") ? in.oneOf("scoreMethod", ScoreMethod.class) : null;
        AttemptGrades.Method method = in.required("attemptMethod") ? in.oneOf("attemptMethod", AttemptGrades.Method.class) : null;
        BigDecimal points = in.required("maxPoints") ? maxPoints(in) : null;
        CompletionRule completion = in.required("completion") ? in.oneOf("completion", CompletionRule.class) : null;
        in.throwIfInvalid();

        // Orden de bloqueos = el del borrado del ítem (material → actividad), como en los cuestionarios.
        if (title != null) materials.renameActivityItem(courseId, itemId, title, ItemKind.SCORM);
        Config current = store.findForUpdate(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(ScormInput::notFound);
        Config next = new Config(itemId, courseId,
                in.has("openAt") ? open : current.openAt(),
                in.has("closeAt") ? close : current.closeAt(),
                in.has("maxAttempts") ? attempts : current.maxAttempts(),
                score == null ? current.scoreMethod() : score,
                method == null ? current.attemptMethod() : method,
                points == null ? current.maxPoints() : points,
                completion == null ? current.completion() : completion);
        if (next.openAt() != null && next.closeAt() != null && !next.openAt().isBefore(next.closeAt())) in.error("closeAt", "beforeOpen");
        in.throwIfInvalid();
        store.update(next);
        return get(courseId, itemId);
    }

    /** La actividad del ítem SCORM de este curso; 404 si no existe o es de otro curso. */
    Config config(UUID courseId, UUID itemId) {
        return store.find(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(ScormInput::notFound);
    }

    private static String title(String raw, ScormInput in) {
        String t = raw == null ? "" : raw.strip();
        if (t.isEmpty() || t.length() > MAX_TITLE) return in.error("title", "length");
        return t;
    }

    /** (0, 1000] con a lo más dos decimales (la columna es numeric(6,2): no se redondea en silencio). */
    private static BigDecimal maxPoints(ScormInput in) {
        BigDecimal v = in.decimal("maxPoints");
        if (v == null) return null;
        if (v.signum() <= 0 || v.compareTo(MAX_POINTS) > 0 || v.stripTrailingZeros().scale() > 2) return in.error("maxPoints", "range");
        return v;
    }
}
