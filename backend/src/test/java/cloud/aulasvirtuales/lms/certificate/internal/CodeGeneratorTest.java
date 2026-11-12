package cloud.aulasvirtuales.lms.certificate.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Código del certificado: 12 caracteres Crockford sin I L O U en tres grupos, y su normalización al buscar. */
class CodeGeneratorTest {

    final CodeGenerator codes = new CodeGenerator();

    @Test
    void formatIsThreeGroupsOfFour() {
        for (int i = 0; i < 200; i++) {
            assertThat(codes.next()).matches("^[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}$");
        }
    }

    @Test
    void usesTheWholeAlphabetAndNoAmbiguousLetters() {
        Set<Character> seen = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            for (char c : codes.next().replace("-", "").toCharArray()) seen.add(c);
        }
        assertThat(seen).hasSize(32).doesNotContain('I', 'L', 'O', 'U');
        assertThat(CodeGenerator.ALPHABET).isEqualTo("0123456789ABCDEFGHJKMNPQRSTVWXYZ");
    }

    @Test
    void codesDoNotRepeat() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) assertThat(seen.add(codes.next())).isTrue();
    }

    @Test
    void normalizeUppercasesAndDropsSpacesAndDashes() {
        assertThat(CodeGenerator.normalize("k7p3 9qx2-m4td")).isEqualTo("K7P39QX2M4TD");
        assertThat(CodeGenerator.normalize(" K7P3-9QX2-M4TD ")).isEqualTo("K7P39QX2M4TD");
    }

    @Test
    void normalizeMapsLookAlikes() {
        assertThat(CodeGenerator.normalize("O1L")).isEqualTo("011");
        assertThat(CodeGenerator.normalize("oil")).isEqualTo("011");
    }

    @Test
    void normalizeOfNullIsEmpty() {
        assertThat(CodeGenerator.normalize(null)).isEmpty();
    }
}
