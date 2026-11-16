package cloud.aulasvirtuales.lms.quiz.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.quiz.internal.importing.ImportService;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;

/** Una pasada de las tareas periódicas sigue con los demás pasos aunque la consulta de uno falle (no espera al minuto siguiente). */
class QuizJobsStepsTest {

    private final AttemptStore attempts = mock(AttemptStore.class);
    private final QuizStore quizzes = mock(QuizStore.class);
    private final ImportService imports = mock(ImportService.class);
    private final QuizJobs jobs = new QuizJobs(attempts, mock(AttemptService.class), quizzes, mock(BankStore.class), mock(QuestionImages.class),
            imports, mock(Courses.class), mock(Enrollments.class), mock(Materials.class), mock(Assets.class), mock(QuizNotifier.class),
            mock(PlatformTransactionManager.class));

    @Test
    void aFailingOverdueQueryDoesNotSkipTheReminderNorTheCleanups() {
        Instant now = Instant.now();
        when(attempts.overdueIds(any(), anyInt())).thenThrow(new DataAccessResourceFailureException("caída"));

        jobs.tick(now);

        verify(quizzes).reminderCandidates(now, QuizJobs.REMINDER_LEAD);
        verify(attempts).deletePreviewsStartedBefore(now.minus(QuizJobs.PREVIEW_AGE));
        verify(imports).purgeExpired();
    }

    @Test
    void aFailingReminderQueryDoesNotSkipTheCleanups() {
        Instant now = Instant.now();
        when(quizzes.reminderCandidates(any(), any())).thenThrow(new DataAccessResourceFailureException("caída"));
        when(attempts.deletePreviewsStartedBefore(any())).thenThrow(new DataAccessResourceFailureException("caída"));

        jobs.tick(now);

        verify(imports).purgeExpired();
    }
}
