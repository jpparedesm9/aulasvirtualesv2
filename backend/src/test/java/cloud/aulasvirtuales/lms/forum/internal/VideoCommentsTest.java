package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** Título {@code m:ss}/{@code h:mm:ss} de un comentario de vídeo y validación de su segundo (spec §5–§6). */
class VideoCommentsTest {

    @Test
    void titleFormats() {
        assertThat(VideoComments.title(0)).isEqualTo("0:00");
        assertThat(VideoComments.title(59)).isEqualTo("0:59");
        assertThat(VideoComments.title(60)).isEqualTo("1:00");
        assertThat(VideoComments.title(222)).isEqualTo("3:42");
        assertThat(VideoComments.title(3599)).isEqualTo("59:59");
        assertThat(VideoComments.title(3600)).isEqualTo("1:00:00");
        assertThat(VideoComments.title(3725)).isEqualTo("1:02:05");
        assertThat(VideoComments.title(86399)).isEqualTo("23:59:59");
    }

    @Test
    void secondBoundariesWithoutDeclaredDuration() {
        assertThat(VideoComments.requireSecond(0, null)).isZero();
        assertThat(VideoComments.requireSecond(86399, null)).isEqualTo(86399);
        assertInvalid(() -> VideoComments.requireSecond(-1, null));
        assertInvalid(() -> VideoComments.requireSecond(86400, null));
        assertInvalid(() -> VideoComments.requireSecond(Integer.MIN_VALUE, null));
        assertInvalid(() -> VideoComments.requireSecond(Integer.MAX_VALUE, null));
        assertInvalid(() -> VideoComments.requireSecond(null, null));
    }

    @Test
    void secondCannotExceedTheDeclaredDuration() {
        assertThat(VideoComments.requireSecond(120, 120)).isEqualTo(120);
        assertThat(VideoComments.requireSecond(0, 0)).isZero();
        assertInvalid(() -> VideoComments.requireSecond(121, 120));
        assertInvalid(() -> VideoComments.requireSecond(1, 0));
        // una duración declarada mayor que el máximo no amplía el máximo
        assertInvalid(() -> VideoComments.requireSecond(86400, 100_000));
    }

    @Test
    void onlyIntegralJsonNumbersAreSeconds() {
        assertThat(VideoComments.secondOf(null)).isNull();
        assertThat(VideoComments.secondOf(42)).isEqualTo(42);
        assertThat(VideoComments.secondOf(-1)).isEqualTo(-1);   // el rango lo valida requireSecond
        assertThat(VideoComments.secondOf(86400L)).isEqualTo(86400);
        assertInvalid(() -> VideoComments.secondOf("12"));
        assertInvalid(() -> VideoComments.secondOf("abc"));
        assertInvalid(() -> VideoComments.secondOf(1.5d));
        assertInvalid(() -> VideoComments.secondOf(12.0d));
        assertInvalid(() -> VideoComments.secondOf(new BigDecimal("12")));
        assertInvalid(() -> VideoComments.secondOf(true));
        assertInvalid(() -> VideoComments.secondOf(99_999_999_999L));
        assertInvalid(() -> VideoComments.secondOf(new BigInteger("123456789012345678901234567890")));
        assertInvalid(() -> VideoComments.secondOf(java.util.List.of(1)));
        assertInvalid(() -> VideoComments.secondOf(java.util.Map.of("s", 1)));
    }

    private static void assertInvalid(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
    }
}
