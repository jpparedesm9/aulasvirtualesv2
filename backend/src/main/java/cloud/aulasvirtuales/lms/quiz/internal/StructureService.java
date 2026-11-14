package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.FixedCandidate;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Slot;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.SlotRow;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * La estructura del cuestionario (spec §6): una lista ordenada de casillas, cada una con una pregunta fija del banco del curso o «una al
 * azar» de una categoría del curso, su puntaje y su página. Se reemplaza entera. Se bloquea con el primer intento real (no de vista
 * previa): 409 {@code QUIZ_STRUCTURE_LOCKED}. Leer es del personal (el resto, 404); reemplazar pide {@code course:update} (403) y un
 * curso que admita escrituras (409).
 */
@Service("quizStructureService")
public class StructureService {

    static final int MAX_SLOTS = 200;
    static final BigDecimal MAX_SLOT_POINTS = new BigDecimal("100");

    /** Una casilla tal como se muestra en el editor. {@code archived}: la pregunta fija dejó el banco (sigue en este cuestionario). */
    public record SlotView(UUID id, int position, int page, UUID questionId, String questionName, QuestionType questionType,
                           boolean archived, UUID randomCategoryId, String categoryName, BigDecimal points) { }

    /** Categoría con menos candidatas que casillas al azar: ningún intento podría empezar (aviso antes de publicar). */
    public record ShortCategory(UUID categoryId, String name, int needed, int available) { }

    public record StructureView(List<SlotView> slots, BigDecimal totalPoints, List<ShortCategory> shortCategories,
                                boolean structureLocked) { }

    private final QuizAccess access;
    private final QuizService quizzes;
    private final QuizStore store;

    StructureService(QuizAccess access, QuizService quizzes, QuizStore store) {
        this.access = access;
        this.quizzes = quizzes;
        this.store = store;
    }

    @Transactional(readOnly = true)
    public StructureView get(UUID courseId, UUID itemId) {
        access.requireStaff(courseId);
        quizzes.config(courseId, itemId);
        return view(itemId);
    }

    /**
     * Reemplaza todas las casillas por {@code body}, una lista {@code [{questionId?|randomCategoryId?, points?, page?}]} (la posición
     * es el orden). Sin puntaje: el de la pregunta fija, o 1 al azar. Sin página: la de la casilla anterior (1 en la primera); las
     * páginas empiezan en 1 y solo crecen de a una ({@code page=order}). Una pregunta archivada que ya estaba en la estructura se acepta
     * (reenviar la lista no falla); añadir otra archivada, no ({@code questionId=invalid}).
     */
    @Transactional
    public StructureView replace(UUID courseId, UUID itemId, JsonNode body) {
        access.requireEdit(courseId).course().requireWritable();
        store.findForUpdate(itemId).filter(c -> c.courseId().equals(courseId)).orElseThrow(QuizInput::notFound);
        if (store.realAttempts(itemId) > 0) throw new DomainException(ErrorCode.QUIZ_STRUCTURE_LOCKED);
        store.replaceSlots(itemId, validated(courseId, itemId, body));
        return view(itemId);
    }

    private record Draft(UUID questionId, UUID categoryId, BigDecimal points, Integer page) { }

    private List<Slot> validated(UUID courseId, UUID itemId, JsonNode body) {
        QuizInput in = new QuizInput(body);
        if (body == null || !body.isArray()) throw QuizInput.invalid("slots", "invalid");
        if (body.size() > MAX_SLOTS) throw QuizInput.invalid("slots", "tooMany");

        // primera pasada: la forma de cada casilla
        List<Draft> drafts = new ArrayList<>();
        Set<UUID> questionIds = new LinkedHashSet<>();
        Set<UUID> categoryIds = new LinkedHashSet<>();
        for (int i = 0; i < body.size(); i++) {
            QuizInput s = in.nested(body.get(i), "slots[" + i + "]");
            if (!s.requireObject("source")) {
                drafts.add(null);
                continue;
            }
            boolean fixed = s.present("questionId");
            boolean random = s.present("randomCategoryId");
            UUID question = s.uuid("questionId");
            UUID category = s.uuid("randomCategoryId");
            if (!fixed && !random) s.error("source", "required");
            if (fixed && random) s.error("source", "invalid");
            Draft d = new Draft(question, category, s.decimal("points"), s.present("page") ? s.integer("page", 1, MAX_SLOTS) : null);
            drafts.add(d);
            if (question != null) questionIds.add(question);
            if (category != null) categoryIds.add(category);
        }
        Map<UUID, FixedCandidate> questions = new HashMap<>();
        store.fixedCandidates(courseId, itemId, questionIds).forEach(q -> questions.put(q.id(), q));
        Set<UUID> categories = new HashSet<>(store.categoriesOf(courseId, categoryIds));

        // segunda pasada: pertenencia al curso, puntajes, repetidas y páginas
        List<Slot> slots = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        int page = 1;
        for (int i = 0; i < drafts.size(); i++) {
            Draft d = drafts.get(i);
            if (d == null) continue;
            QuizInput s = in.nested(null, "slots[" + i + "]");
            BigDecimal points = d.points();
            if (d.questionId() != null && d.categoryId() == null) {
                FixedCandidate q = questions.get(d.questionId());
                if (q == null) {
                    s.error("questionId", "invalid");
                } else {
                    if (!seen.add(q.id())) s.error("questionId", "duplicate");
                    boolean description = q.type() == QuestionType.DESCRIPTION;
                    if (points == null) points = description ? BigDecimal.ZERO : q.defaultPoints();
                    if (description ? points.signum() != 0 : !scorable(points)) s.error("points", "range");
                }
            } else if (d.categoryId() != null && d.questionId() == null) {
                if (!categories.contains(d.categoryId())) s.error("randomCategoryId", "invalid");
                if (points == null) points = BigDecimal.ONE;
                if (!scorable(points)) s.error("points", "range");
            }
            int p = d.page() == null ? page : d.page();
            if (p != page && p != page + 1 || (i == 0 && p != 1)) s.error("page", "order");
            page = p;
            slots.add(new Slot(UUID.randomUUID(), i, p, d.questionId(), d.categoryId(), points));
        }
        in.throwIfInvalid();
        return slots;
    }

    /** Casilla que puntúa: (0, 100] con a lo más dos decimales. */
    private static boolean scorable(BigDecimal v) {
        return v.signum() > 0 && v.compareTo(MAX_SLOT_POINTS) <= 0 && v.stripTrailingZeros().scale() <= 2;
    }

    private StructureView view(UUID itemId) {
        List<SlotView> slots = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (SlotRow r : store.slots(itemId)) {
            Slot s = r.slot();
            slots.add(new SlotView(s.id(), s.position(), s.page(), s.questionId(), r.questionName(), r.questionType(), r.questionArchived(),
                    s.randomCategoryId(), r.categoryName(), s.points()));
            total = total.add(s.points());
        }
        List<ShortCategory> shortOnes = store.randomNeeds(itemId).stream().filter(n -> n.available() < n.needed())
                .map(n -> new ShortCategory(n.categoryId(), n.name(), n.needed(), n.available())).toList();
        return new StructureView(slots, total, shortOnes, store.realAttempts(itemId) > 0);
    }
}
