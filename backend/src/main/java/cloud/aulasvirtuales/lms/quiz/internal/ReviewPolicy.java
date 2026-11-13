package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Moment;
import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Review;

/**
 * Qué deja ver la revisión de un intento enviado (spec §6): hasta el cierre efectivo de la persona, el momento «al terminar el
 * intento»; desde ese cierre, el momento «después del cierre», tal como estén configurados. El personal ve todo ({@link Shown#ALL}).
 * Puro: quien llama decide si el cierre ya pasó y si quien mira es del personal.
 */
final class ReviewPolicy {

    private ReviewPolicy() { }

    /** Lo que se muestra: la nota y los puntos, si respondió bien o mal, la respuesta correcta y la retroalimentación. */
    record Shown(boolean marks, boolean correctness, boolean rightAnswer, boolean feedback) {
        static final Shown ALL = new Shown(true, true, true, true);
    }

    /** {@code closed}: el cierre efectivo de la persona (con su excepción) ya pasó. */
    static Shown shown(Review review, boolean closed) {
        Moment m = closed ? review.afterClose() : review.afterAttempt();
        return new Shown(m.marks(), m.correctness(), m.rightAnswer(), m.feedback());
    }
}
