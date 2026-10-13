package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigInteger;

/**
 * Reglas de un comentario de vídeo (spec §5–§6): el segundo al que se ancla y el título que fija el servidor. El segundo es un
 * entero JSON entre 0 y {@value #MAX_SECOND} (el CHECK de {@code forum_topic.video_second}) y, si el ítem declara su duración, no
 * la supera (la duración exacta vale). Cualquier otra cosa es {@code VALIDATION} (422).
 */
public final class VideoComments {

    /** Último segundo admitido: 23:59:59 (CHECK de V21). */
    public static final int MAX_SECOND = 86_399;

    private VideoComments() { }

    /**
     * El {@code videoSecond} tal como llega en el JSON (sin coerciones de Jackson): nulo si no vino; un entero JSON se devuelve
     * (fuera de rango o no, eso lo decide {@link #requireSecond}); un texto, decimal, booleano, lista u objeto, o un entero que no
     * cabe en {@code int}, es 422.
     */
    public static Integer secondOf(Object json) {
        if (json == null) return null;
        long value = switch (json) {
            case Integer i -> i;
            case Long l -> l;
            case Short s -> s;
            case Byte b -> b;
            case BigInteger big when big.bitLength() < 32 -> big.intValue();
            default -> throw invalid();
        };
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) throw invalid();
        return (int) value;
    }

    /** El segundo validado: obligatorio, en {@code [0, MAX_SECOND]} y no mayor que {@code durationSeconds} si se conoce. */
    static int requireSecond(Integer second, Integer durationSeconds) {
        if (second == null || second < 0 || second > MAX_SECOND) throw invalid();
        if (durationSeconds != null && second > durationSeconds) throw invalid();
        return second;
    }

    /** {@code m:ss} por debajo de una hora ({@code 0:00}, {@code 3:42}); {@code h:mm:ss} desde ella ({@code 1:02:05}). */
    static String title(int second) {
        int h = second / 3600;
        int m = second % 3600 / 60;
        int s = second % 60;
        return h > 0 ? "%d:%02d:%02d".formatted(h, m, s) : "%d:%02d".formatted(m, s);
    }

    private static DomainException invalid() { return new DomainException(ErrorCode.VALIDATION); }
}
