package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.Attempt;
import cloud.aulasvirtuales.lms.quiz.internal.AttemptStore.QuestionRow;
import cloud.aulasvirtuales.lms.quiz.internal.QuizReportService.AttemptRow;
import cloud.aulasvirtuales.lms.quiz.internal.QuizReportService.Person;
import cloud.aulasvirtuales.lms.quiz.internal.QuizReportService.Visible;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.SlotRow;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.shared.csv.CsvWriter;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Los resultados del cuestionario en CSV (spec §8; {@code assignment:grade}, por paralelo), con el formato del CSV del calificador:
 * UTF-8 con BOM, separador {@code ;}, coma decimal (2 decimales, mitad hacia arriba) y defensa contra fórmulas ({@link CsvWriter}).
 * Una fila por intento real de cada estudiante visible, por nombre y número: {@code Nombre;Correo;Intento;Estado;Inicio;Duración
 * (min);Nota;P1 (…);P2 (…);…}. Cada columna es una casilla del cuestionario ({@code quiz_slot.position}), no la posición en que le
 * salió a cada estudiante: con el barajado, la misma pregunta cae en la misma columna para todos (la estructura se bloquea con el
 * primer intento real; sin casilla, se usa la posición del intento). El título dice la pregunta fija ({@code P3 (Nombre)}) o
 * {@code P3 (al azar)}; las celdas, los puntos (vacías si aún no tiene). La hora de inicio va en la zona de la plataforma
 * ({@code app.certificate.zone}, la del calificador y los certificados) como {@code yyyy-MM-dd HH:mm}.
 */
@Service
public class QuizResultsCsv {

    /** El archivo: nombre y contenido. */
    public record Export(String filename, byte[] content) { }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);

    private final QuizAccess access;
    private final QuizReportService report;
    private final AttemptStore store;
    private final QuizStore quizzes;
    private final Materials materials;
    private final Messages messages;
    private final ZoneId zone;

    QuizResultsCsv(QuizAccess access, QuizReportService report, AttemptStore store, QuizStore quizzes, Materials materials, Messages messages,
                   @Value("${app.certificate.zone:America/Guayaquil}") String zone) {
        this.access = access;
        this.report = report;
        this.store = store;
        this.quizzes = quizzes;
        this.materials = materials;
        this.messages = messages;
        this.zone = ZoneId.of(zone);
    }

    /** {@code group}: ausente, {@code none} o un paralelo, como la tabla de intentos. */
    @Transactional(readOnly = true)
    public Export export(UUID courseId, UUID itemId, String group) {
        QuizAccess.Ctx ctx = access.requireGrade(courseId);
        UUID wanted = CourseGroups.parseGroup(group);
        Visible v = report.visible(ctx, itemId, wanted);
        Map<UUID, List<QuestionRow>> questions = store.questionsOf(v.ids());
        Map<UUID, Integer> slotPositions = store.slotPositions(v.ids());
        Map<Integer, SlotRow> slots = new HashMap<>();
        for (SlotRow s : quizzes.slots(itemId)) slots.put(s.slot().position(), s);
        // Por intento: columna (0…) → su pregunta.
        Map<UUID, Map<Integer, QuestionRow>> byColumn = new HashMap<>();
        int columns = slots.keySet().stream().mapToInt(i -> i + 1).max().orElse(0);
        for (Map.Entry<UUID, List<QuestionRow>> e : questions.entrySet()) {
            Map<Integer, QuestionRow> cols = new HashMap<>();
            for (QuestionRow q : e.getValue()) {
                int column = slotPositions.getOrDefault(q.id(), q.position());
                cols.putIfAbsent(column, q);
                columns = Math.max(columns, column + 1);
            }
            byColumn.put(e.getKey(), cols);
        }

        List<String> header = new ArrayList<>(List.of(messages.get("quiz.csv.name"), messages.get("quiz.csv.email"),
                messages.get("quiz.csv.attempt"), messages.get("quiz.csv.state"), messages.get("quiz.csv.started"),
                messages.get("quiz.csv.duration"), messages.get("quiz.csv.grade")));
        for (int i = 0; i < columns; i++) header.add(columnTitle(i, slots.get(i)));
        CsvWriter csv = new CsvWriter(';').row(header);
        for (Attempt a : v.attempts()) {
            Person p = v.people().get(a.userId());
            AttemptRow r = report.row(a, p, v.config());
            List<String> row = new ArrayList<>(List.of(p.name(), p.email() == null ? "" : p.email(), String.valueOf(a.number()),
                    messages.get("quiz.csv.state." + a.state()), DATE.format(a.startedAt().atZone(zone))));
            row.add(r.durationSeconds() == null ? null
                    : decimal(BigDecimal.valueOf(r.durationSeconds()).divide(SIXTY, 2, RoundingMode.HALF_UP)));
            row.add(r.grade() == null ? null : decimal(r.grade()));
            Map<Integer, QuestionRow> cols = byColumn.getOrDefault(a.id(), Map.of());
            for (int i = 0; i < columns; i++) {
                QuestionRow q = cols.get(i);
                row.add(q == null || q.points() == null || q.snapshot().type() == QuestionType.DESCRIPTION ? null : decimal(q.points()));
            }
            csv.row(row);
        }
        String title = materials.activityItem(courseId, itemId, ItemKind.QUIZ).map(ActivityItemView::title).orElse("");
        return new Export("resultados-" + slug(title) + ".csv", csv.toBytes());
    }

    /** {@code P3 (Nombre)} con pregunta fija, {@code P3 (al azar)} con casilla al azar, {@code P3} sin casilla. */
    private String columnTitle(int column, SlotRow slot) {
        String n = String.valueOf(column + 1);
        if (slot == null) return messages.get("quiz.csv.question", n);
        if (slot.slot().questionId() != null && slot.questionName() != null) return messages.get("quiz.csv.question.fixed", n, slot.questionName());
        return messages.get("quiz.csv.question.random", n);
    }

    private static String decimal(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ','); }

    /** El título sin acentos, en minúsculas y con guiones; «cuestionario» si no queda nada. */
    private static String slug(String title) {
        String s = Normalizer.normalize(title, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (s.length() > 60) s = s.substring(0, 60).replaceAll("-+$", "");
        return s.isEmpty() ? "cuestionario" : s;
    }
}
