package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Moment;
import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Review;
import cloud.aulasvirtuales.lms.quiz.internal.ReviewPolicy.Shown;
import org.junit.jupiter.api.Test;

/** Qué ve el estudiante de un intento enviado: el momento «al terminar» hasta su cierre efectivo, y «después del cierre» desde ahí. */
class ReviewPolicyTest {

    @Test
    void defaultsShowOnlyTheMarkUntilTheCloseAndEverythingAfter() {
        assertThat(ReviewPolicy.shown(Review.DEFAULT, false)).isEqualTo(new Shown(true, false, false, false));
        assertThat(ReviewPolicy.shown(Review.DEFAULT, true)).isEqualTo(new Shown(true, true, true, true));
    }

    @Test
    void eachMomentIsTakenAsConfigured() {
        Review review = new Review(new Moment(false, true, false, true), new Moment(true, false, true, false));
        assertThat(ReviewPolicy.shown(review, false)).isEqualTo(new Shown(false, true, false, true));
        assertThat(ReviewPolicy.shown(review, true)).isEqualTo(new Shown(true, false, true, false));
    }

    @Test
    void staffSeesEverything() {
        assertThat(Shown.ALL).isEqualTo(new Shown(true, true, true, true));
    }
}
