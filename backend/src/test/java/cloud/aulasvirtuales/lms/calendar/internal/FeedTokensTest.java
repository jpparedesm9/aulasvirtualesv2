package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FeedTokensTest {
    @Test
    void newTokenIs43Base64UrlCharactersAndDiffersEachTime() {
        String a = FeedTokens.newToken(), b = FeedTokens.newToken();
        assertThat(a).hasSize(43);
        assertThat(FeedTokens.wellFormed(a)).isTrue();
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void hashIsDeterministicSha256InHex() {
        String h = FeedTokens.hash("abc");
        assertThat(h).isEqualTo(FeedTokens.hash("abc")).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(h).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(FeedTokens.hash("abd")).isNotEqualTo(h);
    }

    @Test
    void wellFormedRejectsWrongLengthAndForeignCharacters() {
        String ok = "A".repeat(43);
        assertThat(FeedTokens.wellFormed(ok)).isTrue();
        assertThat(FeedTokens.wellFormed("A".repeat(42))).isFalse();
        assertThat(FeedTokens.wellFormed("A".repeat(44))).isFalse();
        for (String bad : new String[] {"+", "/", "=", " ", ".", "\n"})
            assertThat(FeedTokens.wellFormed("A".repeat(42) + bad)).as("carácter «%s»", bad).isFalse();
        assertThat(FeedTokens.wellFormed("-_".repeat(21) + "a")).isTrue();
        assertThat(FeedTokens.wellFormed(null)).isFalse();
    }
}
