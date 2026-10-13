package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** Cursores opacos del muro {@code (pinned_at, last_activity_at, id)} y de los mensajes {@code (created_at, id)}. */
class ForumCursorTest {

    private static final UUID ID = UUID.fromString("0b6f2d0c-9a8e-4a7e-8f63-2a3c1d9e7b10");

    @Test
    void topicRoundTrip() {
        var pinned = new ForumCursor.Topic(Instant.parse("2026-10-12T08:00:00Z"), Instant.parse("2026-10-12T09:30:00.123456Z"), ID);
        assertThat(ForumCursor.Topic.decode(pinned.encode())).isEqualTo(pinned);
        var unpinned = new ForumCursor.Topic(null, Instant.parse("2026-10-12T09:30:00Z"), ID);
        assertThat(ForumCursor.Topic.decode(unpinned.encode())).isEqualTo(unpinned);
        assertThat(unpinned.pinned()).isFalse();
        assertThat(pinned.pinned()).isTrue();
    }

    @Test
    void postRoundTrip() {
        var post = new ForumCursor.Post(Instant.parse("2026-10-12T09:30:00.000001Z"), ID);
        assertThat(ForumCursor.Post.decode(post.encode())).isEqualTo(post);
    }

    @Test
    void keepsMicrosecondsAndDropsNanoseconds() {
        var cursor = new ForumCursor.Post(Instant.parse("2026-10-12T09:30:00.123456789Z"), ID);
        assertThat(ForumCursor.Post.decode(cursor.encode()).createdAt()).isEqualTo(Instant.parse("2026-10-12T09:30:00.123456Z"));
        var topic = new ForumCursor.Topic(Instant.parse("2026-01-01T00:00:00.000007999Z"), Instant.parse("2026-10-12T09:30:00.654321Z"), ID);
        var decoded = ForumCursor.Topic.decode(topic.encode());
        assertThat(decoded.pinnedAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00.000007Z"));
        assertThat(decoded.lastActivityAt()).isEqualTo(Instant.parse("2026-10-12T09:30:00.654321Z"));
    }

    @Test
    void acceptsYearsOneAndNineThousandNineHundredNinetyNine() {
        Instant first = Instant.parse("0001-01-01T00:00:00Z");
        Instant last = Instant.parse("9999-12-31T23:59:59.999999Z");
        assertThat(ForumCursor.Post.decode(new ForumCursor.Post(first, ID).encode()).createdAt()).isEqualTo(first);
        assertThat(ForumCursor.Post.decode(new ForumCursor.Post(last, ID).encode()).createdAt()).isEqualTo(last);
        assertThat(ForumCursor.Topic.decode(new ForumCursor.Topic(first, last, ID).encode()).pinnedAt()).isEqualTo(first);
    }

    @Test
    void rejectsYearsZeroAndTenThousand() {
        Instant year0 = Instant.parse("0000-12-31T23:59:59Z");
        Instant year10000 = Instant.parse("+10000-01-01T00:00:00Z");
        Instant ok = Instant.parse("2026-10-12T00:00:00Z");
        assertInvalid(() -> ForumCursor.Post.decode(new ForumCursor.Post(year0, ID).encode()));
        assertInvalid(() -> ForumCursor.Post.decode(new ForumCursor.Post(year10000, ID).encode()));
        assertInvalid(() -> ForumCursor.Topic.decode(new ForumCursor.Topic(null, year0, ID).encode()));
        assertInvalid(() -> ForumCursor.Topic.decode(new ForumCursor.Topic(year10000, ok, ID).encode()));
    }

    @Test
    void rejectsGarbageAndMixedKinds() {
        assertInvalid(() -> ForumCursor.Topic.decode(null));
        assertInvalid(() -> ForumCursor.Topic.decode("@@@"));
        assertInvalid(() -> ForumCursor.Topic.decode(b64("basura")));
        assertInvalid(() -> ForumCursor.Topic.decode(b64("T|1|2|no-uuid")));
        assertInvalid(() -> ForumCursor.Topic.decode(b64("T|1|2|" + ID + "|extra")));
        assertInvalid(() -> ForumCursor.Post.decode(b64("P|x|" + ID)));
        // un cursor de mensajes no sirve para el muro ni al revés
        String post = new ForumCursor.Post(Instant.parse("2026-10-12T00:00:00Z"), ID).encode();
        String topic = new ForumCursor.Topic(null, Instant.parse("2026-10-12T00:00:00Z"), ID).encode();
        assertInvalid(() -> ForumCursor.Topic.decode(post));
        assertInvalid(() -> ForumCursor.Post.decode(topic));
    }

    @Test
    void reportRoundTripAndRejectsOtherKinds() {
        var report = new ForumCursor.Report(Instant.parse("2026-10-12T09:30:00.000001Z"), ID);
        assertThat(ForumCursor.Report.decode(report.encode())).isEqualTo(report);
        String post = new ForumCursor.Post(Instant.parse("2026-10-12T00:00:00Z"), ID).encode();
        assertInvalid(() -> ForumCursor.Report.decode(post));
        assertInvalid(() -> ForumCursor.Post.decode(report.encode()));
        assertInvalid(() -> ForumCursor.Report.decode(b64("R|" + Long.MAX_VALUE + "|" + ID)));
    }

    private static String b64(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void searchRoundTripKeepsTheExactFloat() {
        for (float rank : new float[] {0f, 0.0607927f, 0.09910322f, Float.MIN_VALUE, Math.nextUp(0.1f), 1e-30f, Float.MAX_VALUE}) {
            var cursor = new ForumCursor.Search(rank, ID);
            ForumCursor.Search back = ForumCursor.Search.decode(cursor.encode());
            assertThat(Float.floatToIntBits(back.rank())).isEqualTo(Float.floatToIntBits(rank));
            assertThat(back.id()).isEqualTo(ID);
        }
    }

    @Test
    void searchRejectsTamperedOrForeignCursors() {
        String b64 = "S|%s|" + ID;
        for (String plain : new String[] {b64.formatted("7fc00000"), b64.formatted("7f800000"), b64.formatted("bf800000"),
                b64.formatted("123456789"), b64.formatted(""), b64.formatted("+1"), b64.formatted("zz"), "S|3f800000",
                "S|3f800000|x", "P|1|" + ID}) {
            String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
            assertInvalid(() -> ForumCursor.Search.decode(raw));
        }
        assertInvalid(() -> ForumCursor.Search.decode("***"));
        assertInvalid(() -> ForumCursor.Post.decode(new ForumCursor.Search(0.5f, ID).encode()));
    }

    @Test
    void videoTopicRoundTripAndBoundaries() {
        for (int second : new int[] {0, 1, 222, 86399}) {
            var cursor = new ForumCursor.VideoTopic(second, Instant.parse("2026-10-12T09:30:00.000001Z"), ID);
            assertThat(ForumCursor.VideoTopic.decode(cursor.encode())).isEqualTo(cursor);
        }
        String id = "|" + Instant.parse("2026-10-12T00:00:00Z").toEpochMilli() * 1000 + "|" + ID;
        for (String plain : new String[] {"V|-1" + id, "V|86400" + id, "V|+5" + id, "V|" + id, "V|5.0" + id, "V| 5" + id,
                "V|99999999999999999999" + id, "V|007" + id.replace("|" + ID, "|no-uuid"), "V|5|" + Long.MAX_VALUE + "|" + ID,
                "V|5|1", "V|5|1|" + ID + "|x", "T||1|" + ID}) {
            assertInvalid(() -> ForumCursor.VideoTopic.decode(b64(plain)));
        }
        assertInvalid(() -> ForumCursor.VideoTopic.decode(null));
        assertInvalid(() -> ForumCursor.VideoTopic.decode("@@@"));
        assertInvalid(() -> ForumCursor.VideoTopic.decode("A".repeat(20_000)));
        // un cursor del muro no sirve en un espacio de vídeo ni al revés
        String wall = new ForumCursor.Topic(null, Instant.parse("2026-10-12T00:00:00Z"), ID).encode();
        String video = new ForumCursor.VideoTopic(5, Instant.parse("2026-10-12T00:00:00Z"), ID).encode();
        assertInvalid(() -> ForumCursor.VideoTopic.decode(wall));
        assertInvalid(() -> ForumCursor.Topic.decode(video));
        assertInvalid(() -> ForumCursor.Post.decode(video));
    }

    private static void assertInvalid(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
    }
}
