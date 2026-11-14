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
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.shared.csv.CsvWriter;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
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
 * (min);Nota;P1;P2;…}, con los puntos de cada posición del intento (vacíos si aún no tiene). La hora de inicio va en la zona de la
 * plataforma ({@code app.certificate.zone}, la del calificador y los certificados) como {@code yyyy-MM-dd HH:mm}.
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
    private final Materials materials;
    private final Messages messages;
    private final ZoneId zone;

    QuizResultsCsv(QuizAccess access, QuizReportService report, AttemptStore store, Materials materials, Messages messages,
                   @Value("${app.certificate.zone:America/Guayaquil}") String zone) {
        this.access = access;
        this.report = report;
        this.store = store;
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
        int columns = questions.values().stream().mapToInt(List::size).max().orElse(0);

        List<String> header = new ArrayList<>(List.of(messages.get("quiz.csv.name"), messages.get("quiz.csv.email"),
                messages.get("quiz.csv.attempt"), messages.get("quiz.csv.state"), messages.get("quiz.csv.started"),
                messages.get("quiz.csv.duration"), messages.get("quiz.csv.grade")));
        for (int i = 1; i <= columns; i++) header.add(messages.get("quiz.csv.question", String.valueOf(i)));
        CsvWriter csv = new CsvWriter(';').row(header);
        for (Attempt a : v.attempts()) {
            Person p = v.people().get(a.userId());
            AttemptRow r = report.row(a, p, v.config());
            List<String> row = new ArrayList<>(List.of(p.name(), p.email() == null ? "" : p.email(), String.valueOf(a.number()),
                    messages.get("quiz.csv.state." + a.state()), DATE.format(a.startedAt().atZone(zone))));
            row.add(r.durationSeconds() == null ? null
                    : decimal(BigDecimal.valueOf(r.durationSeconds()).divide(SIXTY, 2, RoundingMode.HALF_UP)));
            row.add(r.grade() == null ? null : decimal(r.grade()));
            List<QuestionRow> rows = questions.getOrDefault(a.id(), List.of());
            for (int i = 0; i < columns; i++) {
                QuestionRow q = i < rows.size() ? rows.get(i) : null;
                row.add(q == null || q.points() == null || q.snapshot().type() == QuestionType.DESCRIPTION ? null : decimal(q.points()));
            }
            csv.row(row);
        }
        String title = materials.activityItem(courseId, itemId, ItemKind.QUIZ).map(ActivityItemView::title).orElse("");
        return new Export("resultados-" + slug(title) + ".csv", csv.toBytes());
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
