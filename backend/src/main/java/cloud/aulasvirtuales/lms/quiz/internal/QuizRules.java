package cloud.aulasvirtuales.lms.quiz.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;

/**
 * Class: QuizRules
 *
 * Pure quiz rules (no Spring, no database): a person's effective window, close, time and attempts, and the deadline of an attempt
 * (spec §6 and §8). An exception ({@link Override}) replaces only its non-null fields; the null ones are inherited from the quiz.
 * They are used by the configuration (Task 7), the attempts (Task 8) and the grade in the gradebook (Task 9).
 *
 * Watch out: the nested record is called {@code Override}; outside this class it is referred to qualified ({@code QuizRules.Override})
 * so it does not shadow the {@code java.lang.Override} annotation.
 */
public final class QuizRules {

    private QuizRules() { }

    /** A person's window: not open yet, open, or closed (the close is hard: there is no late submission). */
    public enum Window { NOT_OPEN, OPEN, CLOSED }

    /** What decides the quiz window. Null dates = no date; null {@code maxAttempts} = unlimited; null limit = untimed. */
    public record Settings(Instant openAt, Instant closeAt, Integer timeLimitMinutes, Integer maxAttempts) { }

    /** A person's exception: each null field is inherited from the quiz. */
    public record Override(Instant openAt, Instant closeAt, Integer timeLimitMinutes, Integer maxAttempts) { }

    /** What the student sees at a review moment. */
    public record Moment(boolean marks, boolean correctness, boolean rightAnswer, boolean feedback) { }

    /** Review options (column {@code quiz_activity.review}): when the attempt ends and after the close. */
    public record Review(Moment afterAttempt, Moment afterClose) {
        /** Default: when it ends, only the grade; after the close, everything (the same DEFAULT as the column). */
        public static final Review DEFAULT = new Review(new Moment(true, false, false, false), new Moment(true, true, true, true));
    }

    public static Instant effectiveOpen(Settings s, Override o) {
        return o != null && o.openAt() != null ? o.openAt() : s.openAt();
    }

    public static Instant effectiveClose(Settings s, Override o) {
        return o != null && o.closeAt() != null ? o.closeAt() : s.closeAt();
    }

    public static Integer effectiveTimeLimit(Settings s, Override o) {
        return o != null && o.timeLimitMinutes() != null ? o.timeLimitMinutes() : s.timeLimitMinutes();
    }

    /** Allowed attempts; null = unlimited. */
    public static Integer effectiveAttempts(Settings s, Override o) {
        return o != null && o.maxAttempts() != null ? o.maxAttempts() : s.maxAttempts();
    }

    /**
     * Function: window
     *
     * NOT_OPEN before the opening; CLOSED from the close onwards (inclusive); OPEN otherwise.
     */
    public static Window window(Settings s, Override o, Instant now) {
        Instant open = effectiveOpen(s, o);
        Instant close = effectiveClose(s, o);
        if (close != null && !now.isBefore(close)) return Window.CLOSED;
        if (open != null && now.isBefore(open)) return Window.NOT_OPEN;
        return Window.OPEN;
    }

    /**
     * Function: deadline
     *
     * Deadline of an attempt = min(start + limit, effective close); null if there is neither limit nor close.
     */
    public static Instant deadline(Instant startedAt, Settings s, Override o) {
        Integer limit = effectiveTimeLimit(s, o);
        Instant byTime = limit == null ? null : startedAt.plus(Duration.ofMinutes(limit));
        Instant close = effectiveClose(s, o);
        if (byTime == null) return close;
        if (close == null) return byTime;
        return byTime.isBefore(close) ? byTime : close;
    }

    /**
     * The typed access password (stripped of surrounding whitespace) is the quiz's. In constant time: the SHA-256 hashes of both are
     * compared with {@link MessageDigest#isEqual}, so the timing reveals neither how many characters matched nor the length of the real one.
     */
    public static boolean passwordMatches(String expected, String given) {
        if (expected == null) return true;
        if (given == null) return false;
        return MessageDigest.isEqual(sha256(expected), sha256(given.strip()));
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
