package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.forum.internal.SpaceView.Kind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.junit.jupiter.api.Test;

/** Texto que se indexa de un mensaje y su hash (spec §5). */
class SemanticTextTest {

    @Test
    void rootPrependsTitle() {
        assertThat(SemanticText.of("Entrega tardía", "¿Se puede subir después?", true, Kind.WALL))
                .contains("Entrega tardía\n\n¿Se puede subir después?");
        assertThat(SemanticText.of("Debate", "Mi opinión", true, Kind.ACTIVITY)).contains("Debate\n\nMi opinión");
    }

    @Test
    void replyUsesBodyOnly() {
        assertThat(SemanticText.of("Entrega tardía", "  Sí, hasta el viernes.  ", false, Kind.WALL)).contains("Sí, hasta el viernes.");
    }

    @Test
    void videoRootDoesNotPrependTitle() {
        assertThat(SemanticText.of("3:42", "No entiendo este paso", true, Kind.VIDEO)).contains("No entiendo este paso");
    }

    @Test
    void truncatesTo8000() {
        String body = "a".repeat(9000);
        assertThat(SemanticText.of(null, body, false, Kind.WALL)).hasValueSatisfying(t -> assertThat(t).hasSize(8000));
        assertThat(SemanticText.of("Título", body, true, Kind.WALL))
                .hasValueSatisfying(t -> assertThat(t).hasSize(8000).startsWith("Título\n\naaa"));
        // nunca parte un par sustituto (el texto sigue siendo UTF-16 válido y no supera el límite de embed)
        String emoji = "a".repeat(7999) + "😀" + "b".repeat(10);
        assertThat(SemanticText.of(null, emoji, false, Kind.WALL)).hasValueSatisfying(t -> {
            assertThat(t).hasSize(7999);
            assertThat(Character.isHighSurrogate(t.charAt(t.length() - 1))).isFalse();
        });
    }

    @Test
    void tooShortIsEmpty() {
        assertThat(SemanticText.of(null, "ok", false, Kind.WALL)).isEmpty();
        assertThat(SemanticText.of(null, "  a b  ", false, Kind.WALL)).isEmpty();
        assertThat(SemanticText.of(null, "...!!", false, Kind.WALL)).isEmpty();
        assertThat(SemanticText.of(null, "   ", false, Kind.WALL)).isEmpty();
        assertThat(SemanticText.of(null, null, false, Kind.WALL)).isEmpty();
        assertThat(SemanticText.of("3:42", "+1", true, Kind.VIDEO)).as("el título de vídeo no cuenta").isEmpty();
        assertThat(SemanticText.of(null, "sí!", false, Kind.WALL)).isEmpty();
        assertThat(SemanticText.of(null, "abc", false, Kind.WALL)).contains("abc");
        assertThat(SemanticText.of("Hola", "+1", true, Kind.WALL)).as("en la raíz cuenta el título").contains("Hola\n\n+1");
    }

    @Test
    void hashIsStableAndSensitive() throws Exception {
        byte[] h = SemanticText.hash("Entrega tardía");
        assertThat(h).hasSize(32).isEqualTo(SemanticText.hash("Entrega tardía"));
        assertThat(h).isEqualTo(MessageDigest.getInstance("SHA-256").digest("Entrega tardía".getBytes(StandardCharsets.UTF_8)));
        assertThat(SemanticText.hash("Entrega tardia")).isNotEqualTo(h);
        assertThat(SemanticText.hash("Entrega tardía ")).isNotEqualTo(h);
    }
}
