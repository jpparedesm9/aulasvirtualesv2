package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

/**
 * Cursores opacos (base64url) de la paginación por keyset del foro, con instantes en microsegundos (la precisión de Postgres)
 * acotados a los años 1..9999; cualquier entrada que no sea un cursor emitido aquí es {@code VALIDATION} (422), nunca un 500.
 * Cada tipo lleva su prefijo, así un cursor de mensajes no se acepta en el muro ni al revés.
 */
final class ForumCursor {

    private static final long MIN_MICROS = micros(Instant.parse("0001-01-01T00:00:00Z"));
    private static final long MAX_MICROS = micros(Instant.parse("9999-12-31T23:59:59.999999Z"));

    private ForumCursor() { }

    /**
     * Posición en el muro, ordenado por {@code pinned_at DESC NULLS LAST, last_activity_at DESC, id DESC}. Guarda el instante de
     * fijado (no solo la marca) porque los fijados se ordenan entre sí por él; {@code pinnedAt == null} = tema sin fijar.
     */
    record Topic(Instant pinnedAt, Instant lastActivityAt, UUID id) {

        boolean pinned() { return pinnedAt != null; }

        String encode() {
            return ForumCursor.encode("T|" + (pinnedAt == null ? "" : micros(pinnedAt)) + "|" + micros(lastActivityAt) + "|" + id);
        }

        static Topic decode(String raw) {
            try {
                String[] p = parts(raw, "T", 4);
                return new Topic(p[1].isEmpty() ? null : instant(p[1]), instant(p[2]), UUID.fromString(p[3]));
            } catch (RuntimeException e) {
                throw invalid();
            }
        }
    }

    /**
     * Posición en un espacio de vídeo, ordenado por {@code video_second, created_at, id} ascendente (prefijo {@code V}: un cursor
     * del muro no vale aquí ni al revés). El segundo son solo dígitos dentro de {@code [0, VideoComments.MAX_SECOND]}.
     */
    record VideoTopic(int second, Instant createdAt, UUID id) {

        String encode() { return ForumCursor.encode("V|" + second + "|" + micros(createdAt) + "|" + id); }

        static VideoTopic decode(String raw) {
            try {
                String[] p = parts(raw, "V", 4);
                if (!p[1].matches("\\d{1,5}")) throw new IllegalArgumentException();
                int second = Integer.parseInt(p[1]);
                if (second > VideoComments.MAX_SECOND) throw new IllegalArgumentException();
                return new VideoTopic(second, instant(p[2]), UUID.fromString(p[3]));
            } catch (RuntimeException e) {
                throw invalid();
            }
        }
    }

    /** Posición en los comentarios de un tema, del más nuevo al más viejo: {@code created_at, id} descendente. */
    record Post(Instant createdAt, UUID id) {

        String encode() { return ForumCursor.encode("P|" + micros(createdAt) + "|" + id); }

        static Post decode(String raw) {
            try {
                String[] p = parts(raw, "P", 3);
                return new Post(instant(p[1]), UUID.fromString(p[2]));
            } catch (RuntimeException e) {
                throw invalid();
            }
        }
    }

    /** Posición en la cola de reportes pendientes, ordenada por {@code created_at, id} ascendente (los más antiguos primero). */
    record Report(Instant createdAt, UUID id) {

        String encode() { return ForumCursor.encode("R|" + micros(createdAt) + "|" + id); }

        static Report decode(String raw) {
            try {
                String[] p = parts(raw, "R", 3);
                return new Report(instant(p[1]), UUID.fromString(p[2]));
            } catch (RuntimeException e) {
                throw invalid();
            }
        }
    }

    /**
     * Posición en el informe de participación, ordenado por {@code (nombre normalizado, id)} ascendente. El nombre viaja en
     * base64url (puede contener cualquier carácter, también la barra vertical del separador) y acotado en longitud.
     */
    record Participation(String nameKey, UUID id) {

        static final int MAX_NAME_KEY = 1000;

        String encode() {
            return ForumCursor.encode("U|" + Base64.getUrlEncoder().withoutPadding().encodeToString(nameKey.getBytes(StandardCharsets.UTF_8))
                    + "|" + id);
        }

        static Participation decode(String raw) {
            try {
                String[] p = parts(raw, "U", 3);
                String key = new String(Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8);
                if (key.length() > MAX_NAME_KEY) throw new IllegalArgumentException();
                return new Participation(key, UUID.fromString(p[2]));
            } catch (RuntimeException e) {
                throw invalid();
            }
        }
    }

    /**
     * Posición en los resultados de búsqueda, ordenados por {@code rank DESC, id DESC}. El rango ({@code real} de Postgres) viaja
     * como los bits IEEE-754 del {@code float} en hexadecimal: se recupera exacto (sin redondeos de texto) y los empates se
     * deshacen por id. Un rango no finito o negativo no lo emite nunca {@code ts_rank} ⇒ 422.
     */
    record Search(float rank, UUID id) {

        String encode() { return ForumCursor.encode("S|" + Integer.toHexString(Float.floatToIntBits(rank)) + "|" + id); }

        static Search decode(String raw) {
            try {
                String[] p = parts(raw, "S", 3);
                if (p[1].isEmpty() || p[1].length() > 8 || !p[1].chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
                    throw new IllegalArgumentException();
                }
                float rank = Float.intBitsToFloat(Integer.parseUnsignedInt(p[1], 16));
                if (!Float.isFinite(rank) || rank < 0f) throw new IllegalArgumentException();
                return new Search(rank, UUID.fromString(p[2]));
            } catch (RuntimeException e) {
                throw invalid();
            }
        }
    }

    private static String encode(String plain) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
    }

    private static String[] parts(String raw, String kind, int count) {
        String[] parts = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split("\\|", -1);
        if (parts.length != count || !kind.equals(parts[0])) throw new IllegalArgumentException();
        return parts;
    }

    private static Instant instant(String raw) {
        long micros = Long.parseLong(raw);
        if (micros < MIN_MICROS || micros > MAX_MICROS) throw new IllegalArgumentException();
        return Instant.EPOCH.plus(micros, ChronoUnit.MICROS);
    }

    private static long micros(Instant at) { return ChronoUnit.MICROS.between(Instant.EPOCH, at); }

    private static DomainException invalid() { return new DomainException(ErrorCode.VALIDATION); }
}
