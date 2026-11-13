package cloud.aulasvirtuales.lms.quiz.internal.grading;

/** Tipo de una pregunta del banco. {@code DESCRIPTION} es texto informativo: sin respuesta ni puntaje. */
public enum QuestionType {
    SINGLE_CHOICE,
    MULTI_CHOICE,
    TRUE_FALSE,
    SHORT_ANSWER,
    NUMERICAL,
    MATCHING,
    ORDERING,
    ESSAY,
    DESCRIPTION
}
