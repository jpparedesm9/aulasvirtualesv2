package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Banco de preguntas, cuestionarios, intentos e historial, después de los ítems del material (orden 70) a los que referencian, de
 * las tareas (75) y antes del calificador (80). Los intentos referencian a los usuarios, cuya tabla se respalda antes (orden 30);
 * cada tabla va después de aquellas a las que apunta.
 */
@Component
class QuizBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 76; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("quiz_question_category", "t.id"),
                BackupTable.of("quiz_question", "t.id"),
                BackupTable.of("quiz_activity", "t.item_id"),
                BackupTable.of("quiz_slot", "t.id"),
                BackupTable.of("quiz_override", "t.id"),
                BackupTable.of("quiz_attempt", "t.id"),
                BackupTable.of("quiz_attempt_question", "t.id"),
                BackupTable.of("quiz_grade_history", "t.id"));
    }
}
