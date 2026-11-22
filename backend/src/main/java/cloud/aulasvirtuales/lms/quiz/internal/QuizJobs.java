package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.quiz.internal.QuizStore.Config;
import cloud.aulasvirtuales.lms.quiz.internal.importing.ImportService;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: QuizJobs
 *
 * Trabajos periódicos de los cuestionarios sobre la institución del contexto (spec §7 y §9). Cada intento, cuestionario o imagen va en
 * su propia transacción: el fallo de uno no impide los demás y reintentar es seguro.
 *
 * Las tareas automáticas saltan los cursos de solo lectura, con una excepción (spec §7): el envío de intentos, que envía los vencidos
 * de todos los cursos y todos los que siguen en curso en un curso de solo lectura, con lo guardado. No cambia nada que el estudiante no
 * hubiera guardado ya y evita intentos abiertos para siempre.
 */
@Component
class QuizJobs {

    private static final Logger log = LoggerFactory.getLogger(QuizJobs.class);

    /** Antelación del recordatorio de cierre. */
    static final Duration REMINDER_LEAD = Duration.ofHours(24);
    /** Las vistas previas del personal se borran pasado este tiempo desde que empezaron. */
    static final Duration PREVIEW_AGE = Duration.ofHours(24);
    /** Intentos que el envío automático manda como mucho en una pasada. */
    static final int SUBMIT_BATCH = 500;
    /** Una imagen completada que ninguna pregunta ni foto de intento usa pasado este tiempo se considera abandonada (como las tareas). */
    static final Duration ORPHAN_IMAGE_AGE = Duration.ofHours(24);

    private final AttemptStore attempts;
    private final AttemptService attemptService;
    private final QuizStore quizzes;
    private final BankStore bank;
    private final QuestionImages images;
    private final ImportService imports;
    private final Courses courses;
    private final Enrollments enrollments;
    private final Materials materials;
    private final Assets assets;
    private final QuizNotifier notifier;
    private final TransactionTemplate tx;

    QuizJobs(AttemptStore attempts, AttemptService attemptService, QuizStore quizzes, BankStore bank, QuestionImages images,
             ImportService imports, Courses courses, Enrollments enrollments, Materials materials, Assets assets, QuizNotifier notifier,
             PlatformTransactionManager txManager) {
        this.attempts = attempts;
        this.attemptService = attemptService;
        this.quizzes = quizzes;
        this.bank = bank;
        this.images = images;
        this.imports = imports;
        this.courses = courses;
        this.enrollments = enrollments;
        this.materials = materials;
        this.assets = assets;
        this.notifier = notifier;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Una pasada a la hora {@code now} ({@code app.quiz.tick}): envíos automáticos, recordatorios y limpiezas cortas. Idempotente. Cada
     * paso por separado: si la consulta de uno falla, los demás siguen en esta misma pasada.
     */
    void tick(Instant now) {
        step("envío automático", () -> submitDue(now));
        step("recordatorio", () -> remind(now));
        step("recordatorio de excepciones", () -> remindOverrides(now));
        step("vistas previas", () -> {
            int previews = Optional.ofNullable(tx.execute(st -> attempts.deletePreviewsStartedBefore(now.minus(PREVIEW_AGE)))).orElse(0);
            if (previews > 0) log.debug("Cuestionarios: {} vistas previas borradas", previews);
        });
        step("importaciones vencidas", () -> {
            int expired = imports.purgeExpired();
            if (expired > 0) log.debug("Cuestionarios: {} importaciones vencidas borradas", expired);
        });
    }

    private static void step(String what, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            // solo la clase de la excepción: nunca el mensaje ni datos de personas
            log.warn("Trabajo de cuestionarios fallido ({}): {}", what, e.getClass().getName());
        }
    }

    /**
     * Los vencidos de todos los cursos y los en curso de los cursos de solo lectura, cada uno en su transacción: como mucho
     * {@link #SUBMIT_BATCH} por pasada (los de hora límite más antigua primero); el resto, en la siguiente. Se envían con su hora límite,
     * así que esperar una pasada no cambia nada para la persona.
     */
    private void submitDue(Instant now) {
        Set<UUID> due = tx.execute(st -> {
            Set<UUID> ids = new LinkedHashSet<>(attempts.overdueIds(now, SUBMIT_BATCH));
            List<UUID> open = ids.size() < SUBMIT_BATCH ? attempts.coursesInProgress() : List.of();
            if (!open.isEmpty()) ids.addAll(attempts.inProgressIn(courses.readOnlyAmong(open), SUBMIT_BATCH - ids.size()));
            return ids;
        });
        for (UUID id : due) {
            try {
                attemptService.submitBySystem(id, now);
            } catch (RuntimeException e) {
                // solo la clase de la excepción: nunca el mensaje ni datos de personas
                log.warn("Envío automático de intento fallido (intento {}): {}", id, e.getClass().getName());
            }
        }
    }

    /** El recordatorio de cierre; un curso de solo lectura se salta sin reclamar (sale si el periodo se reabre antes del cierre). */
    private void remind(Instant now) {
        List<Config> candidates = tx.execute(st -> {
            List<Config> due = quizzes.reminderCandidates(now, REMINDER_LEAD);
            Set<UUID> readOnly = courses.readOnlyAmong(due.stream().map(Config::courseId).distinct().toList());
            return due.stream().filter(c -> !readOnly.contains(c.courseId())).toList();
        });
        for (Config c : candidates) {
            try {
                tx.executeWithoutResult(st -> remind(c, now));
            } catch (RuntimeException e) {
                log.warn("Recordatorio de cuestionario fallido (ítem {}): {}", c.itemId(), e.getClass().getName());
            }
        }
    }

    /**
     * Dentro de la transacción del cuestionario: sin publicar (visible para los estudiantes en {@code now}) no se avisa ni se marca; si
     * no, se reclama la marca y se avisa a los estudiantes matriculados vigentes sin intentos enviados cuyo cierre es el general o, con
     * una excepción, cae también en la ventana del recordatorio: a quien su excepción le da más tiempo (o ya le cerró) no se le avisa de
     * un cierre que no es el suyo. Si algo falla después, la transacción deshace también la marca.
     */
    private void remind(Config c, Instant now) {
        Optional<ActivityItemView> item = materials.liveActivityItem(c.courseId(), c.itemId(), now, ItemKind.QUIZ);
        if (item.isEmpty() || !quizzes.claimReminder(c.itemId(), now, REMINDER_LEAD)) return;
        Set<UUID> submitted = attempts.submitterIds(c.itemId());
        Set<UUID> remindedByOverride = quizzes.overrideRemindedUsers(c.itemId());   // ya avisados al cierre de su excepción
        Map<UUID, Instant> ownClose = new HashMap<>();
        for (QuizStore.OverrideRow o : quizzes.overrides(c.itemId())) if (o.closeAt() != null) ownClose.put(o.userId(), o.closeAt());
        Instant limit = now.plus(REMINDER_LEAD);
        List<UUID> recipients = enrollments.enrolledStudentIds(c.courseId()).stream()
                .filter(id -> !submitted.contains(id))
                .filter(id -> !remindedByOverride.contains(id))
                .filter(id -> {
                    Instant own = ownClose.get(id);
                    return own == null || (own.isAfter(now) && !own.isAfter(limit));
                })
                .toList();
        notifier.reminder(c.courseId(), c.itemId(), item.get().title(), recipients);
        // quien recibe este aviso por su cierre propio dentro de la ventana no recibe otro a la misma hora
        quizzes.markOverrideRemindersSent(c.itemId(), recipients.stream().filter(ownClose::containsKey).toList(), now);
    }

    /**
     * El recordatorio al cierre propio de cada excepción (cierre dentro de {@link #REMINDER_LEAD}, sin aviso): el mismo aviso, una vez,
     * a esa persona si sigue matriculada y no tiene un intento enviado. Un curso de solo lectura se salta sin reclamar.
     */
    private void remindOverrides(Instant now) {
        List<QuizStore.OverrideReminder> candidates = tx.execute(st -> {
            List<QuizStore.OverrideReminder> due = quizzes.overrideReminderCandidates(now, REMINDER_LEAD);
            Set<UUID> readOnly = courses.readOnlyAmong(due.stream().map(QuizStore.OverrideReminder::courseId).distinct().toList());
            return due.stream().filter(c -> !readOnly.contains(c.courseId())).toList();
        });
        for (QuizStore.OverrideReminder c : candidates) {
            try {
                tx.executeWithoutResult(st -> remindOverride(c, now));
            } catch (RuntimeException e) {
                log.warn("Recordatorio de excepción de cuestionario fallido (ítem {}): {}", c.itemId(), e.getClass().getName());
            }
        }
    }

    /** Sin publicar no se avisa ni se marca; si no, se reclama la marca de la excepción y se avisa, o se deja marcada si ya no corresponde. */
    private void remindOverride(QuizStore.OverrideReminder c, Instant now) {
        Optional<ActivityItemView> item = materials.liveActivityItem(c.courseId(), c.itemId(), now, ItemKind.QUIZ);
        if (item.isEmpty() || !quizzes.claimOverrideReminder(c.itemId(), c.userId(), now, REMINDER_LEAD)) return;
        if (!enrollments.enrolledStudentIds(c.courseId()).contains(c.userId()) || attempts.submitterIds(c.itemId()).contains(c.userId())) return;
        notifier.reminder(c.courseId(), c.itemId(), item.get().title(), List.of(c.userId()));
    }

    /**
     * El barrido diario ({@code app.quiz.cleanup-delay}): borra las imágenes {@code QUIZ_IMAGE} READY completadas hace más de
     * {@link #ORPHAN_IMAGE_AGE} que no usa ninguna pregunta ni ninguna foto de intento (subidas que nunca llegaron a una pregunta, o que
     * solo guardaban vistas previas ya borradas), y devuelve cuántas. Cada una se vuelve a comprobar y se borra en su transacción
     * ({@link QuestionImages#deleteUnreferenced}). Una pregunta que la adjuntara justo entonces (más de 24 h después de subirla) se
     * quedaría con una imagen que ya no existe, que la vista omite.
     */
    int cleanupImages(Instant now) {
        List<UUID> candidates = tx.execute(st -> {
            List<UUID> ready = assets.readyIdsCompletedBefore(AssetPurpose.QUIZ_IMAGE, now.minus(ORPHAN_IMAGE_AGE));
            Set<UUID> used = bank.referencedImages(ready);
            return ready.stream().filter(id -> !used.contains(id)).sorted().toList();
        });
        int removed = 0;
        for (UUID id : candidates) {
            try {
                removed += Optional.ofNullable(tx.execute(st -> images.deleteUnreferenced(List.of(id)))).orElse(0);
            } catch (RuntimeException e) {
                log.warn("Limpieza de imagen de pregunta fallida (asset {}): {}", id, e.getClass().getName());
            }
        }
        return removed;
    }
}
