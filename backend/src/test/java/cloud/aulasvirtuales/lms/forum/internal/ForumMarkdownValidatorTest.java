package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ForumMarkdownValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "<script>alert(1)</script>",
            "[x](javascript:alert(1))",
            "[x](JaVaScRiPt:alert(1))",
            "[x](//evil.test)",
            "[x][ref]\n\n[ref]: https://a.test",
            "<https://a.test>",
            "![img](https://a.test/x.png)",
            "[x](http://a.test)",
            "[x](/\\evil)",
            "a\u0000b",
            "   ",
            ""})
    void bodyRejectsUnsafeOrInvalidContent(String raw) {
        assertThatThrownBy(() -> ForumMarkdownValidator.requireBody(raw))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.VALIDATION);
    }

    @Test
    void bodyRejectsNullAndTooLong() {
        assertThatThrownBy(() -> ForumMarkdownValidator.requireBody(null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> ForumMarkdownValidator.requireBody("a".repeat(10_001)))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.VALIDATION);
    }

    @Test
    void bodyAcceptsExactlyMaxLength() {
        assertThat(ForumMarkdownValidator.requireBody("a".repeat(10_000))).hasSize(10_000);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "**hola** [curso](/courses/1)",
            "> cita\n\n- a\n- b",
            "https://youtu.be/dQw4w9WgXcQ",
            "Ñandú áéíóú 😀 ¿qué tal?"})
    void bodyAcceptsSafeMarkdownUnchanged(String raw) {
        assertThat(ForumMarkdownValidator.requireBody(raw)).isEqualTo(raw);
    }

    @Test
    void bodyIsTrimmedAndLineEndingsNormalized() {
        assertThat(ForumMarkdownValidator.requireBody("  a\r\nb\tc\r\n\r\n")).isEqualTo("a\nb\tc");
    }

    @Test
    void titleIsTrimmedAndAccepted() {
        assertThat(ForumMarkdownValidator.requireTitle("  ¿Cómo entrego la tarea? ")).isEqualTo("¿Cómo entrego la tarea?");
        assertThat(ForumMarkdownValidator.requireTitle("a".repeat(200))).hasSize(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "linea1\nlinea2", "linea1\r\nlinea2", "a\tb", "a\u0000b"})
    void titleRejectsInvalid(String raw) {
        assertThatThrownBy(() -> ForumMarkdownValidator.requireTitle(raw))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.VALIDATION);
    }

    @Test
    void titleRejectsNullAndTooLong() {
        assertThatThrownBy(() -> ForumMarkdownValidator.requireTitle(null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> ForumMarkdownValidator.requireTitle("a".repeat(201)))
                .isInstanceOf(DomainException.class)
                .extracting(e -> ((DomainException) e).code()).isEqualTo(ErrorCode.VALIDATION);
    }
}
