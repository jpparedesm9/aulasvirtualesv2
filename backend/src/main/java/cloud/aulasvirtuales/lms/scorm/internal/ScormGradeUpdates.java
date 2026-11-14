package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.scorm.ScormGradeChanged;
import cloud.aulasvirtuales.lms.scorm.internal.ScormActivityStore.Config;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring.AttemptTracks;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * La nota SCORM de una persona, que se calcula al pedirla ({@link ScormScoring#grade} sobre {@link ScormAttemptStore#attemptsWithTracks}),
 * y el aviso de que cambió: quien escribe toma {@link #current} antes de escribir y llama a {@link #publishIfChanged} después, en la misma
 * transacción; solo si la nota cambió se publica {@link ScormGradeChanged}. Lo usan el guardado, el lanzamiento (un intento que nace
 * terminado) y el borrado de intentos.
 */
@Component
public class ScormGradeUpdates {

    private final ScormAttemptStore attempts;
    private final ApplicationEventPublisher events;

    ScormGradeUpdates(ScormAttemptStore attempts, ApplicationEventPublisher events) {
        this.attempts = attempts;
        this.events = events;
    }

    /** La nota de la actividad para la persona ahora (vacía: ningún intento tiene nota). */
    public Optional<BigDecimal> current(Config c, UUID userId) {
        return ScormScoring.grade(c.scoreMethod(), c.attemptMethod(), c.maxPoints(), attempts.attemptsWithTracks(c.itemId(), userId));
    }

    /** Compara con {@code before} (de {@link #current}, antes de escribir) y, si cambió, publica {@link ScormGradeChanged}. */
    public void publishIfChanged(Config c, UUID userId, Optional<BigDecimal> before, Instant now) {
        publish(c, userId, before, current(c, userId), now);
    }

    /** Como {@link #publishIfChanged(Config, UUID, Optional, Instant)} con los intentos ya leídos tras escribir (ahorra una lectura). */
    void publishIfChanged(Config c, UUID userId, Optional<BigDecimal> before, List<AttemptTracks> after, Instant now) {
        publish(c, userId, before, ScormScoring.grade(c.scoreMethod(), c.attemptMethod(), c.maxPoints(), after), now);
    }

    private void publish(Config c, UUID userId, Optional<BigDecimal> before, Optional<BigDecimal> after, Instant now) {
        if (same(before, after)) return;
        events.publishEvent(new ScormGradeChanged(c.courseId(), c.itemId(), userId, now));
    }

    private static boolean same(Optional<BigDecimal> a, Optional<BigDecimal> b) {
        return a.isPresent() == b.isPresent() && (a.isEmpty() || a.get().compareTo(b.get()) == 0);
    }
}
