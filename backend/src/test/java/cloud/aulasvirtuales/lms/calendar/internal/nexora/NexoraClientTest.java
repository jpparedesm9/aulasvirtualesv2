package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.AddParticipant;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.Connected;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.CreateMeeting;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.MeetingState;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.SessionInfo;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Nexora REST client against {@link FakeNexora}. */
class NexoraClientTest {

    private static final String KEY = "nx_test_key_AAAAAAAAAAAA";
    private static final Pattern MEETING_ID = Pattern.compile("^mtg_[0-9A-HJKMNP-TV-Z]{26}$");

    private final FakeNexora fake = FakeNexora.get();
    private NexoraClient client;
    private NexoraConfig config;

    @BeforeEach
    void setUp() {
        fake.reset();
        client = clientFor(Duration.ofSeconds(5));
        config = new NexoraConfig(KEY, fake.baseUrl(), "");
    }

    @AfterEach
    void tearDown() { client.close(); }

    private static NexoraClient clientFor(Duration timeout) {
        return new NexoraClient(new NexoraProperties("", timeout, timeout, "classroom"), JsonMapper.builder().build());
    }

    @Test
    void createMeetingSendsTitleAndMetadataOnlyAndReturnsId() {
        String id = client.createMeeting(config, new CreateMeeting("Clase 1", "evt-42"));

        assertThat(id).matches(MEETING_ID);
        assertThat(fake.meetingsCreated()).isEqualTo(1);
        JsonNode body = fake.lastCreateMeeting();
        assertThat(body.path("title").asString()).isEqualTo("Clase 1");
        assertThat(body.path("metadata").asString()).isEqualTo("evt-42");
        // the room cap and the permissions are left to Nexora's defaults
        assertThat(body.has("maxParticipants")).isFalse();
        assertThat(body.has("permissions")).isFalse();
        assertThat(body.size()).isEqualTo(2);
        FakeNexora.Request r = fake.requests().getFirst();
        assertThat(r.method()).isEqualTo("POST");
        assertThat(r.path()).isEqualTo("/v1/meetings");
        assertThat(r.authorization()).isEqualTo("Bearer " + KEY);
    }

    @Test
    void createMeetingSendsTheMediaProfileWhenGiven() {
        client.createMeeting(config, new CreateMeeting("Clase 1", "evt-42", "classroom"));

        JsonNode body = fake.lastCreateMeeting();
        assertThat(body.path("mediaProfile").asString()).isEqualTo("classroom");
        assertThat(body.size()).isEqualTo(3);
    }

    @Test
    void aNexoraWithoutMediaProfilesRefusesTheProfileAsAValidationError() {
        fake.setMediaProfilesEnabled(false);

        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase 1", "evt-42", "classroom")))
                .isInstanceOfSatisfying(NexoraException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo("VALIDATION_ERROR");
                });
        assertThat(fake.meetingsCreated()).isZero();
        // the same meeting without the profile is accepted
        assertThat(client.createMeeting(config, new CreateMeeting("Clase 1", "evt-42"))).matches(MEETING_ID);
    }

    @Test
    void createMeetingOmitsABlankMediaProfile() {
        client.createMeeting(config, new CreateMeeting("Clase 1", "evt-42", ""));

        assertThat(fake.lastCreateMeeting().has("mediaProfile")).isFalse();
    }

    @Test
    void createMeetingOmitsMetadataWhenAbsent() {
        client.createMeeting(config, new CreateMeeting("Clase 2", null));

        assertThat(fake.lastCreateMeeting().has("metadata")).isFalse();
    }

    @Test
    void addParticipantSendsRoleNameExternalIdAndExpiresAt() {
        String meeting = client.createMeeting(config, new CreateMeeting("Clase", null));
        Instant expires = Instant.parse("2026-12-06T15:30:00.789Z");

        String token = client.addParticipant(config, meeting, new AddParticipant("host", "Ana Docente", "user-42", expires));

        assertThat(token).isEqualTo("fake-nexora-token-user-42");
        assertThat(fake.participants()).hasSize(1);
        FakeNexora.Participant p = fake.participants().getFirst();
        assertThat(p.meetingId()).isEqualTo(meeting);
        assertThat(p.authorization()).isEqualTo("Bearer " + KEY);
        assertThat(p.body().path("role").asString()).isEqualTo("host");
        assertThat(p.body().path("name").asString()).isEqualTo("Ana Docente");
        assertThat(p.body().path("externalId").asString()).isEqualTo("user-42");
        assertThat(p.body().path("expiresAt").asString()).isEqualTo("2026-12-06T15:30:00Z");
        assertThat(p.body().size()).isEqualTo(4);
    }

    @Test
    void suspendedTenantMapsToCode402TenantSuspended() {
        fake.failNextWith(402, "TENANT_SUSPENDED");

        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", null)))
                .isInstanceOfSatisfying(NexoraException.class, e -> {
                    assertThat(e.status()).isEqualTo(402);
                    assertThat(e.code()).isEqualTo("TENANT_SUSPENDED");
                    assertThat(e.isTransient()).isFalse();
                });
    }

    @Test
    void budgetExceededKeepsItsOwnCode() {
        fake.failNextWith(402, "BUDGET_EXCEEDED");

        assertThatThrownBy(() -> client.checkKey(config))
                .isInstanceOfSatisfying(NexoraException.class, e -> {
                    assertThat(e.status()).isEqualTo(402);
                    assertThat(e.code()).isEqualTo("BUDGET_EXCEEDED");
                });
    }

    @Test
    void serviceDisabledMapsTo403() {
        fake.failNextWith(403, "SERVICE_DISABLED");

        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", null)))
                .isInstanceOfSatisfying(NexoraException.class, e -> {
                    assertThat(e.status()).isEqualTo(403);
                    assertThat(e.code()).isEqualTo("SERVICE_DISABLED");
                    assertThat(e.isTransient()).isFalse();
                });
    }

    @Test
    void rateLimitedIsTransient() {
        fake.failNextWith(429, "RATE_LIMITED");

        assertThatThrownBy(() -> client.connect(config, "https://api.example.com/api/webhooks/nexora"))
                .isInstanceOfSatisfying(NexoraException.class, e -> {
                    assertThat(e.status()).isEqualTo(429);
                    assertThat(e.code()).isEqualTo("RATE_LIMITED");
                    assertThat(e.isTransient()).isTrue();
                });
        assertThat(new NexoraException(500, "INTERNAL").isTransient()).isTrue();
        assertThat(new NexoraException(0, "timeout").isTransient()).isTrue();
        assertThat(new NexoraException(400, "VALIDATION_ERROR").isTransient()).isFalse();
    }

    @Test
    void invalidKeyIsRejectedWith401() {
        NexoraConfig bad = new NexoraConfig("not-an-nx-key", fake.baseUrl(), "");

        assertThatThrownBy(() -> client.checkKey(bad))
                .isInstanceOfSatisfying(NexoraException.class, e -> {
                    assertThat(e.status()).isEqualTo(401);
                    assertThat(e.code()).isEqualTo("INVALID_KEY");
                });
    }

    @Test
    void checkKeySucceedsOnOkServiceMeetings() {
        client.checkKey(config);

        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().getFirst().method()).isEqualTo("GET");
        assertThat(fake.requests().getFirst().path()).isEqualTo("/v1/key");
    }

    @Test
    void meetingReturnsStatusAndNotFoundReturnsEmptyMeeting() {
        String meeting = client.createMeeting(config, new CreateMeeting("Clase", null));

        assertThat(client.meeting(config, meeting)).contains(new MeetingState("idle"));
        assertThat(client.meeting(config, "mtg_" + "0".repeat(26))).isEqualTo(Optional.empty());
    }

    @Test
    void notFoundWithAnotherCodeOrNoCodeIsAnErrorNotAnEmptyResult() {
        String meeting = client.createMeeting(config, new CreateMeeting("Clase", null));

        // a 404 from a wrong base URL, a proxy or an unknown route does not say NOT_FOUND: it must not read as "deleted" or "no sessions"
        for (String body : List.of("{\"error\":{\"code\":\"ROUTE_MISSING\",\"message\":\"x\"}}", "<html>404 from a proxy</html>", "")) {
            fake.failNextWithBody(404, body);
            assertThatThrownBy(() -> client.meeting(config, meeting))
                    .isInstanceOfSatisfying(NexoraException.class, e -> assertThat(e.status()).isEqualTo(404));
            fake.failNextWithBody(404, body);
            assertThatThrownBy(() -> client.sessions(config, meeting))
                    .isInstanceOfSatisfying(NexoraException.class, e -> assertThat(e.status()).isEqualTo(404));
        }
    }

    @Test
    void realNotFoundStillMapsToEmptyResults() {
        fake.failNextWith(404, "NOT_FOUND");
        assertThat(client.meeting(config, "mtg_" + "0".repeat(26))).isEmpty();
        fake.failNextWith(404, "NOT_FOUND");
        assertThat(client.sessions(config, "mtg_" + "0".repeat(26))).isEmpty();
    }

    @Test
    void endAndDeleteMeeting() {
        String meeting = client.createMeeting(config, new CreateMeeting("Clase", null));

        client.endMeeting(config, meeting);
        client.deleteMeeting(config, meeting);

        List<FakeNexora.Request> rs = fake.requests();
        assertThat(rs.get(1).method()).isEqualTo("POST");
        assertThat(rs.get(1).path()).isEqualTo("/v1/meetings/" + meeting + "/end");
        assertThat(rs.get(2).method()).isEqualTo("DELETE");
        assertThat(rs.get(2).path()).isEqualTo("/v1/meetings/" + meeting);
        assertThat(client.meeting(config, meeting)).isEmpty();
    }

    @Test
    void sessionsAreParsedAndOpenSessionHasNoEnd() {
        String meeting = client.createMeeting(config, new CreateMeeting("Clase", null));
        SessionInfo closed = new SessionInfo("rms_" + "1".repeat(26), Instant.parse("2026-12-06T15:00:00Z"), Instant.parse("2026-12-06T16:00:00Z"), 7200);
        SessionInfo open = new SessionInfo("rms_" + "2".repeat(26), Instant.parse("2026-12-06T17:00:00Z"), null, 60);
        fake.sessions(meeting, List.of(closed, open));

        assertThat(client.sessions(config, meeting)).containsExactly(closed, open);
        assertThat(client.sessions(config, "mtg_" + "0".repeat(26))).isEmpty();
    }

    @Test
    void connectReturnsSecretAndVersion() {
        fake.setSecret("whsec-test-secret-0123456789");

        Connected c = client.connect(config, "https://api.example.com/api/webhooks/nexora");

        assertThat(c.secret()).isEqualTo("whsec-test-secret-0123456789");
        assertThat(c.secretsVersion()).isNotBlank();
        assertThat(c.webhookUrl()).isEqualTo("https://api.example.com/api/webhooks/nexora");
        FakeNexora.Request r = fake.requests().getFirst();
        assertThat(r.method()).isEqualTo("POST");
        assertThat(r.path()).isEqualTo("/v1/integration/connect");
        assertThat(JsonMapper.builder().build().readTree(r.body()).path("webhookUrl").asString()).isEqualTo("https://api.example.com/api/webhooks/nexora");
        assertThat(c.toString()).doesNotContain("whsec-test-secret-0123456789");
    }

    @Test
    void exceptionMessageHasNoBodyOrToken() {
        fake.failNextWith(500, "INTERNAL");

        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", null)))
                .isInstanceOfSatisfying(NexoraException.class, e -> {
                    assertThat(e.getMessage()).isEqualTo("Nexora: INTERNAL (HTTP 500)");
                    assertThat(e.getMessage()).doesNotContain(FakeNexora.ERROR_MARKER).doesNotContain(KEY);
                });
        // a code that is not UPPER_SNAKE (could be repeating what was sent) is never copied
        fake.failNextWithBody(400, "{\"error\":{\"code\":\"" + FakeNexora.ERROR_MARKER + "\",\"message\":\"" + KEY + "\"}}");
        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", null)))
                .isInstanceOfSatisfying(NexoraException.class, e -> {
                    assertThat(e.code()).isEqualTo("http");
                    assertThat(e.getMessage()).isEqualTo("Nexora: http (HTTP 400)");
                });
        // not JSON at all
        fake.failNextWithBody(400, "plain text with " + FakeNexora.ERROR_MARKER);
        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", null)))
                .isInstanceOfSatisfying(NexoraException.class, e -> assertThat(e.getMessage()).isEqualTo("Nexora: http (HTTP 400)"));
    }

    @Test
    void unreachableServerIsTransientAndMessageHasNoTokenOrUrl() {
        NexoraConfig nowhere = new NexoraConfig(KEY, "http://127.0.0.1:1", "");

        assertThatThrownBy(() -> client.checkKey(nowhere))
                .isInstanceOfSatisfying(NexoraException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.code()).isEqualTo("unreachable");
                    assertThat(e.isTransient()).isTrue();
                    assertThat(e.getMessage()).doesNotContain(KEY).doesNotContain("127.0.0.1");
                });
    }

    @Test
    void badMeetingReferenceNeverReachesTheUrl() {
        assertThatThrownBy(() -> client.endMeeting(config, "../v1/integration"))
                .isInstanceOfSatisfying(NexoraException.class, e -> assertThat(e.code()).isEqualTo("bad-config"));
        assertThat(fake.requests()).isEmpty();
    }

    @Test
    void noRedirectsFollowed() {
        fake.redirectNextTo(fake.baseUrl() + "/v1/elsewhere");

        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", null)))
                .isInstanceOfSatisfying(NexoraException.class, e -> assertThat(e.status()).isEqualTo(302));
        assertThat(fake.requests()).hasSize(1);
        assertThat(fake.requests().stream().map(FakeNexora.Request::path)).doesNotContain("/v1/elsewhere");
    }
}
