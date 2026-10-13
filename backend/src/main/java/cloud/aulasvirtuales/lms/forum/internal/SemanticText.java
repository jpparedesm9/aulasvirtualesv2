package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.forum.internal.SpaceView.Kind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;

/**
 * Texto que la búsqueda semántica indexa de un mensaje (spec §5) y su hash. Es el cuerpo tal cual (Markdown sin transformar),
 * sin espacios en los extremos; en la raíz de un tema se antepone «título\n\n», salvo en los espacios {@link Kind#VIDEO} (su título
 * es el minuto, «3:42», y no aporta significado). Se recorta a {@link #MAX_CHARS} unidades UTF-16 (el límite de
 * {@code AiGateway.embed}) sin partir un par sustituto. Un texto con menos de {@link #MIN_USEFUL} letras o cifras no se indexa.
 */
final class SemanticText {

    /** Tope de caracteres (unidades UTF-16, como lo mide el gateway) de un texto a embeber. */
    static final int MAX_CHARS = 8000;

    /** Mínimo de caracteres útiles (letras o cifras) para indexar. */
    static final int MIN_USEFUL = 3;

    private SemanticText() { }

    /** El texto a indexar, o vacío si queda demasiado corto. {@code title} solo se usa si {@code root}. */
    static Optional<String> of(String title, String body, boolean root, Kind kind) {
        String b = body == null ? "" : body.strip();
        String t = root && kind != Kind.VIDEO && title != null ? title.strip() : "";
        String text = t.isEmpty() ? b : b.isEmpty() ? t : t + "\n\n" + b;
        if (text.length() > MAX_CHARS) {
            int end = Character.isHighSurrogate(text.charAt(MAX_CHARS - 1)) ? MAX_CHARS - 1 : MAX_CHARS;
            text = text.substring(0, end);
        }
        long useful = text.codePoints().filter(Character::isLetterOrDigit).limit(MIN_USEFUL).count();
        return useful < MIN_USEFUL ? Optional.empty() : Optional.of(text);
    }

    /**
     * Hash del texto <b>fuente</b> que se guarda en {@code forum_post_embedding.text_hash}: SHA-256 en UTF-8 de
     * {@code prefijo + "\n\n" + cuerpo}, con los campos crudos (sin recortar), donde el prefijo es el título en la raíz fuera de los
     * vídeos y vacío en el resto. Es exactamente lo que calcula {@link EmbeddingStore} en SQL
     * ({@code sha256(convert_to(CASE … END || E'\n\n' || p.body, 'UTF8'))}), para detectar allí qué mensajes cambiaron sin
     * leer su texto. El texto indexado ({@link #of}) es función de esos mismos campos.
     */
    static byte[] sourceHash(String title, String body, boolean root, Kind kind) {
        String prefix = root && kind != Kind.VIDEO && title != null ? title : "";
        return hash(prefix + "\n\n" + (body == null ? "" : body));
    }

    /** SHA-256 del texto en UTF-8. */
    static byte[] hash(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);   // SHA-256 es obligatorio en toda JVM
        }
    }
}
