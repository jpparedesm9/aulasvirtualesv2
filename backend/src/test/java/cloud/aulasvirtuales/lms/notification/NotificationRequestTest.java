package cloud.aulasvirtuales.lms.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NotificationRequestTest {

    private static NotificationRequest withLink(String link) {
        return new NotificationRequest("forum.reply", Set.of(), null, null, List.of(), link);
    }

    private static NotificationRequest withParams(List<String> params) {
        return new NotificationRequest("forum.reply", Set.of(), null, null, params, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"//x", "http://x", "x", "", "/\\evil.test", "/a\\b", "/a\nb", "/a\rb", "/a\tb", "/a\u0000b", "/a\u007fb"})
    void invalidLinksAreRejected(String link) {
        assertThatThrownBy(() -> withLink(link)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void linkLongerThan512IsRejectedAnd512IsAccepted() {
        assertThatThrownBy(() -> withLink("/" + "a".repeat(512))).isInstanceOf(IllegalArgumentException.class);
        assertThat(withLink("/" + "a".repeat(511)).link()).hasSize(512);
    }

    @Test
    void internalPathAndNullLinkAreValid() {
        assertThat(withLink("/courses/1").link()).isEqualTo("/courses/1");
        assertThat(withLink(null).link()).isNull();
    }

    @Test
    void moreThanFiveParamsOrOneOver200CharactersIsRejected() {
        assertThatThrownBy(() -> withParams(List.of("a", "b", "c", "d", "e", "f"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> withParams(List.of("a".repeat(201)))).isInstanceOf(IllegalArgumentException.class);
        assertThat(withParams(List.of("a", "b", "c", "d", "a".repeat(200))).params()).hasSize(5);
    }

    @Test
    void nullParamElementIsRejected() {
        List<String> params = new ArrayList<>();
        params.add(null);
        assertThatThrownBy(() -> withParams(params)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nullParamsBecomeEmptyAndTheListIsCopiedDefensively() {
        assertThat(withParams(null).params()).isEmpty();

        List<String> mutable = new ArrayList<>(List.of("a"));
        NotificationRequest request = withParams(mutable);
        mutable.add("b");
        assertThat(request.params()).containsExactly("a");
        assertThatThrownBy(() -> request.params().add("c")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void typeMustBeNonBlankAndRecipientsNonNull() {
        assertThatThrownBy(() -> new NotificationRequest(" ", Set.of(), null, null, List.of(), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationRequest(null, Set.of(), null, null, List.of(), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationRequest("forum.reply", null, null, null, List.of(), null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void emptyRecipientsAreValidAndAnyCollectionIsAccepted() {
        assertThat(withLink(null).recipients()).isEmpty();
        UUID id = UUID.randomUUID();
        Set<UUID> set = new HashSet<>(List.of(id));
        assertThat(new NotificationRequest("forum.reply", set, null, null, List.of(), null).recipients()).containsExactly(id);
    }

    @Test
    void clampParamIsNullSafeAndTruncatesToTheMaximum() {
        assertThat(NotificationRequest.clampParam(null)).isEmpty();
        assertThat(NotificationRequest.clampParam("Ana")).isEqualTo("Ana");
        assertThat(NotificationRequest.clampParam("a".repeat(200))).hasSize(200);
        assertThat(NotificationRequest.clampParam("a".repeat(201))).isEqualTo("a".repeat(200));
        assertThat(NotificationRequest.clampParam("a".repeat(300))).hasSize(NotificationRequest.MAX_PARAM_LENGTH);
    }

    @Test
    void clampParamDoesNotSplitASurrogatePair() {
        String emoji = "\uD83D\uDE00";
        String clamped = NotificationRequest.clampParam("a".repeat(199) + emoji + "zzz");
        assertThat(clamped).isEqualTo("a".repeat(199));
        assertThat(NotificationRequest.clampParam("a".repeat(198) + emoji + "zzz")).hasSize(200).endsWith(emoji);
        assertThat(withParams(List.of(clamped)).params()).hasSize(1);
    }
}
