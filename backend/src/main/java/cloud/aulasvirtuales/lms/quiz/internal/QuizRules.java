package cloud.aulasvirtuales.lms.quiz.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;

/**
 * Class: QuizRules
 *
 * Reglas puras del cuestionario (sin Spring ni base): la ventana, el cierre, el tiempo y los intentos efectivos de una persona, y la
 * hora límite de un intento (spec §6 y §8). Una excepción ({@link Override}) reemplaza solo sus campos no nulos; los nulos se heredan
 * del cuestionario. Las usan la configuración (Tarea 7), los intentos (Tarea 8) y la nota en el calificador (Tarea 9).
 *
 * Ojo: el registro anidado se llama {@code Override}; fuera de esta clase se nombra calificado ({@code QuizRules.Override}) para
 * no tapar la anotación {@code java.lang.Override}.
 */
public final class QuizRules {

    private QuizRules() { }

    /** La ventana de una persona: aún no abre, abierta, o cerrada (el cierre es duro: no hay entrega tardía). */
    public enum Window { NOT_OPEN, OPEN, CLOSED }

    /** Lo que decide la ventana del cuestionario. Fechas nulas = sin fecha; {@code maxAttempts} nulo = ilimitados; límite nulo = sin tiempo. */
    public record Settings(Instant openAt, Instant closeAt, Integer timeLimitMinutes, Integer maxAttempts) { }

    /** Excepción de una persona: cada campo nulo se hereda del cuestionario. */
    public record Override(Instant openAt, Instant closeAt, Integer timeLimitMinutes, Integer maxAttempts) { }

    /** Qué ve el estudiante en un momento de la revisión. */
    public record Moment(boolean marks, boolean correctness, boolean rightAnswer, boolean feedback) { }

    /** Opciones de revisión (columna {@code quiz_activity.review}): al terminar el intento y después del cierre. */
    public record Review(Moment afterAttempt, Moment afterClose) {
        /** Por defecto: al terminar, solo la nota; después del cierre, todo (el mismo DEFAULT de la columna). */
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

    /** Intentos permitidos; nulo = ilimitados. */
    public static Integer effectiveAttempts(Settings s, Override o) {
        return o != null && o.maxAttempts() != null ? o.maxAttempts() : s.maxAttempts();
    }

    /**
     * Function: window
     *
     * NOT_OPEN antes de la apertura; CLOSED desde el cierre (inclusive); OPEN en el resto.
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
     * Hora límite de un intento = mín(inicio + límite, cierre efectivo); nula si no hay ni límite ni cierre.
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
     * La contraseña de acceso escrita (sin espacios en los extremos) es la del cuestionario. En tiempo constante: se comparan los SHA-256
     * de las dos con {@link MessageDigest#isEqual}, así el tiempo no dice cuántos caracteres acertó ni el largo de la buena.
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
