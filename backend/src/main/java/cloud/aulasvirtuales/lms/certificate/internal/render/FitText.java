package cloud.aulasvirtuales.lms.certificate.internal.render;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.font.PDFont;

/**
 * Medir, encoger y partir texto para que nada se salga del papel (spec frente C §5.3): primero se encoge hasta un tamaño mínimo
 * ({@link #size}) y, si aun así no cabe, se parte en líneas ({@link #lines}); lo que no quepa en la última línea se corta con «…».
 * {@link #fit} junta los dos pasos. Los textos deben pasar antes por {@link #printable} con la misma fuente.
 */
public final class FitText {

    static final String ELLIPSIS = "…";

    private FitText() { }

    /** El mayor tamaño entre {@code minSize} y {@code maxSize} con el que el texto cabe en una línea (o {@code minSize}). */
    public static float size(PDFont f, String text, float maxWidth, float maxSize, float minSize) {
        float atOne = width(f, text, 1f);
        if (atOne <= 0f) {
            return maxSize;
        }
        float fit = (float) (Math.floor(maxWidth / atOne * 10) / 10);   // por debajo, en décimas: nunca se pasa del ancho
        return Math.max(minSize, Math.min(maxSize, fit));
    }

    /**
     * Parte por palabras en líneas de como mucho {@code maxWidth} (una palabra más ancha que la línea se parte por letras).
     * Si sobran líneas, la última junta el resto y se corta con «…».
     */
    public static List<String> lines(PDFont f, String text, float maxWidth, float size, int maxLines) {
        if (maxLines < 1) {
            throw new IllegalArgumentException("maxLines < 1");
        }
        List<String> out = new ArrayList<>();
        String current = "";
        for (String word : text.trim().split(" +")) {
            if (word.isEmpty()) {
                continue;
            }
            String candidate = current.isEmpty() ? word : current + " " + word;
            if (width(f, candidate, size) <= maxWidth) {
                current = candidate;
                continue;
            }
            if (!current.isEmpty()) {
                out.add(current);
            }
            current = word;
            while (width(f, current, size) > maxWidth) {
                int cut = longestPrefix(f, current, maxWidth, size, "");
                out.add(current.substring(0, cut));
                current = current.substring(cut);
            }
        }
        if (!current.isEmpty()) {
            out.add(current);
        }
        if (out.size() <= maxLines) {
            return out;
        }
        List<String> kept = new ArrayList<>(out.subList(0, maxLines - 1));
        String rest = String.join(" ", out.subList(maxLines - 1, out.size()));
        int cut = longestPrefix(f, rest, maxWidth, size, ELLIPSIS);
        kept.add(rest.substring(0, cut).stripTrailing() + ELLIPSIS);
        return kept;
    }

    /** Tamaño y líneas con que se dibuja un texto. */
    public record Fitted(float size, List<String> lines) { }

    /**
     * En una línea, encoge desde {@code maxSize} hasta {@code wrapSize}; si no cabe, parte en hasta {@code maxLines} líneas con el
     * mayor tamaño (de medio en medio punto, hasta {@code minSize}) con el que entra entero; si ni así, corta al mínimo con «…».
     */
    public static Fitted fit(PDFont f, String text, float maxWidth, float maxSize, float wrapSize, float minSize, int maxLines) {
        float size = size(f, text, maxWidth, maxSize, wrapSize);
        if (width(f, text, size) <= maxWidth) {
            return new Fitted(size, text.isEmpty() ? List.of() : List.of(text));
        }
        for (float s = Math.min(size, maxSize); s >= minSize; s -= 0.5f) {
            List<String> lines = lines(f, text, maxWidth, s, maxLines);
            if (!lines.getLast().endsWith(ELLIPSIS) || text.endsWith(ELLIPSIS)) {
                return new Fitted(s, lines);
            }
        }
        return new Fitted(minSize, lines(f, text, maxWidth, minSize, maxLines));
    }

    /** Ancho en puntos del texto con la fuente y el tamaño dados. */
    public static float width(PDFont f, String text, float size) {
        try {
            return f.getStringWidth(text) / 1000f * size;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * El texto listo para dibujar: NFC, cualquier espacio (saltos, tabuladores) como un solo espacio, sin espacios en los extremos,
     * y «?» en lugar de lo que la fuente no puede dibujar (por ejemplo, escrituras CJK con Noto Sans/Serif latinas).
     */
    static String printable(PDFont f, String text) {
        if (text == null) {
            return "";
        }
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFC).replaceAll("[\\s\\p{Z}\\p{Cc}]+", " ").trim();
        StringBuilder sb = new StringBuilder(normalized.length());
        normalized.codePoints().forEach(cp -> sb.appendCodePoint(drawable(f, cp) ? cp : '?'));
        return sb.toString();
    }

    private static boolean drawable(PDFont f, int codePoint) {
        try {
            f.encode(new String(Character.toChars(codePoint)));
            return true;
        } catch (IllegalArgumentException | IOException e) {
            return false;
        }
    }

    /** Índice (en chars, sin partir un par sustituto) del prefijo más largo que, seguido de {@code suffix}, cabe en el ancho. */
    private static int longestPrefix(PDFont f, String text, float maxWidth, float size, String suffix) {
        int best = text.isEmpty() ? 0 : Character.charCount(text.codePointAt(0));   // al menos un carácter: siempre avanza
        int i = 0;
        while (i < text.length()) {
            int next = i + Character.charCount(text.codePointAt(i));
            if (width(f, text.substring(0, next).stripTrailing() + suffix, size) > maxWidth) {
                break;
            }
            best = next;
            i = next;
        }
        return Math.min(best, text.length());
    }
}
