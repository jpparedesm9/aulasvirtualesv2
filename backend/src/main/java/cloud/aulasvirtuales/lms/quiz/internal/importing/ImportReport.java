package cloud.aulasvirtuales.lms.quiz.internal.importing;

import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.support.DefaultMessageSourceResolvable;

/**
 * Vista previa de una importación (spec §10): {@code total} preguntas del archivo, cuántas se importan por tipo, las categorías que las
 * reciben, las omitidas con su motivo y las que se importan simplificadas. El {@code token} confirma esta misma vista previa.
 */
public record ImportReport(String token, String format, int total, Map<QuestionType, Integer> byType, List<String> categories,
                           List<Skipped> skipped, List<Simplified> simplified) {

    public record Skipped(int index, String name, String reason) { }

    public record Simplified(int index, String name) { }

    /** El informe de las preguntas leídas, aún sin token. */
    public static ImportReport of(String format, List<ImportedQuestion> questions) {
        Map<QuestionType, Integer> byType = new EnumMap<>(QuestionType.class);
        Set<String> categories = new LinkedHashSet<>();
        List<Skipped> skipped = new ArrayList<>();
        List<Simplified> simplified = new ArrayList<>();
        for (ImportedQuestion q : questions) {
            if (!q.importable()) {
                skipped.add(new Skipped(q.index(), q.name(), q.skipReason()));
                continue;
            }
            byType.merge(q.type(), 1, Integer::sum);
            if (q.category() != null) categories.add(q.category());
            if (q.simplified()) simplified.add(new Simplified(q.index(), q.name()));
        }
        return new ImportReport(null, format, questions.size(), Collections.unmodifiableMap(byType), List.copyOf(categories),
                List.copyOf(skipped), List.copyOf(simplified));
    }

    ImportReport withToken(String value) {
        return new ImportReport(value, format, total, byType, categories, skipped, simplified);
    }

    /**
     * 422 {@code IMPORT_FILE_INVALID} con su motivo ({@code import.file.<motivo>}), como la importación CSV del calificador:
     * {@code upload-too-large}, {@code too-many-questions}, {@code invalid-xml}, {@code too-complex}, {@code quiz-not-utf8} o {@code no-questions}.
     */
    static DomainException fileInvalid(String reason) {
        return new DomainException(ErrorCode.IMPORT_FILE_INVALID, new DefaultMessageSourceResolvable(new String[]{"import.file." + reason}, reason))
                .withProperty("reason", reason);
    }
}
