package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.AddParticipant;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.CreateMeeting;
import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RealtimeKitClient.RecordingStatus;
import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Class: RealtimeKitClientTest
 *
 * RealtimeKit REST client against {@link FakeRealtimeKit}. The settings validators are tested in SettingRegistryTest (the registry is
 * private to the module).
 */
class RealtimeKitClientTest {

    private static final String ACCOUNT = "0123456789abcdef0123456789abcdef";
    private static final String APP = "11111111-2222-3333-4444-555555555555";
    private static final String TOKEN = "cf-api-token-AAAAAAAA";

    private final FakeRealtimeKit fake = FakeRealtimeKit.get();
    private RealtimeKitClient client;
    private RealtimeKitConfig config;

    @BeforeEach
    void setUp() {
        fake.reset();
        client = new RealtimeKitClient(new RealtimeKitProperties(fake.baseUrl(), fake.webhookKeysUrl(), Duration.ofSeconds(5), Duration.ofSeconds(5)),
                JsonMapper.builder().build());
        config = new RealtimeKitConfig(ACCOUNT, APP, TOKEN, "bandeja-test", "inbox-access-key", "inbox-secret-key", "", "");
    }

    @AfterEach
    void tearDown() { client.close(); }

    @Test
    void createMeetingDoesNotRecordOnStartAndSendsStorageConfig() {
        UUID id = client.createMeeting(config, new CreateMeeting("Clase 1", 3600, "abc123_", "tenant/evento"));

        assertThat(id).isNotNull();
        assertThat(fake.meetingsCreated()).isEqualTo(1);
        assertThat(fake.lastCreateAuthorization()).isEqualTo("Bearer " + TOKEN);
        JsonNode body = fake.lastCreateMeeting();
        assertThat(body.path("title").asString()).isEqualTo("Clase 1");
        assertThat(body.path("record_on_start").asBoolean(true)).as("no graba sola").isFalse();
        JsonNode rec = body.path("recording_config");
        assertThat(rec.path("max_seconds").asInt()).isEqualTo(3600);
        assertThat(rec.path("file_name_prefix").asString()).isEqualTo("abc123_");
        JsonNode storage = rec.path("storage_config");
        assertThat(storage.path("type").asString()).isEqualTo(RealtimeKitClient.STORAGE_TYPE);
        assertThat(storage.path("bucket").asString()).isEqualTo("bandeja-test");
        assertThat(storage.path("path").asString()).isEqualTo("tenant/evento");
        assertThat(storage.path("access_key").asString()).isEqualTo("inbox-access-key");
        assertThat(storage.path("secret").asString()).isEqualTo("inbox-secret-key");
        assertThat(storage.path("region").asString()).isEqualTo("auto");
        assertThat(storage.path("host").asString()).isEqualTo(ACCOUNT + ".r2.cloudflarestorage.com");
        // the real API rejects unknown keys in storage_config (400 "unrecognized_keys")
        assertThat(storage.has("account_id")).isFalse();
        assertThat(storage.has("accountId")).isFalse();
        assertThat(rec.path("realtimekit_bucket_config").path("enabled").asBoolean()).isTrue();
    }

    @Test
    void createMeetingKeepsStorageConfigWithInbox() {
        client.createMeeting(config, new CreateMeeting("Clase 1", 3600, "abc123_", "tenant/evento"));

        JsonNode rec = fake.lastCreateMeeting().path("recording_config");
        assertThat(rec.has("storage_config")).isTrue();
        assertThat(rec.path("storage_config").path("bucket").asString()).isEqualTo("bandeja-test");
    }

    @Test
    void createMeetingOmitsStorageConfigWithoutInbox() {
        RealtimeKitConfig noInbox = new RealtimeKitConfig(ACCOUNT, APP, TOKEN, "", "stale-access", "stale-secret", "", "");

        client.createMeeting(noInbox, new CreateMeeting("Clase 1", 3600, "abc123_", "tenant/evento"));

        JsonNode rec = fake.lastCreateMeeting().path("recording_config");
        assertThat(rec.has("storage_config")).isFalse();
        assertThat(rec.path("realtimekit_bucket_config").path("enabled").asBoolean()).isTrue();
        assertThat(rec.path("file_name_prefix").asString()).isEqualTo("abc123_");
    }

    @Test
    void addParticipantReturnsTokenAndSetsExpiry() {
        UUID meeting = client.createMeeting(config, new CreateMeeting("Clase", 3600, "p_", "t/e"));
        UUID user = UUID.randomUUID();
        Instant expires = Instant.parse("2026-11-03T15:30:00Z");

        String token = client.addParticipant(config, new AddParticipant(meeting, user, "Ana Docente", null, "group_call_host", expires));

        assertThat(token).isEqualTo("fake-client-token-" + user);
        assertThat(fake.participants()).hasSize(1);
        FakeRealtimeKit.Participant sent = fake.participants().getFirst();
        assertThat(sent.meetingId()).isEqualTo(meeting);
        assertThat(sent.authorization()).isEqualTo("Bearer " + TOKEN);
        assertThat(sent.body().path("custom_participant_id").asString()).isEqualTo(user.toString());
        assertThat(sent.body().path("preset_name").asString()).isEqualTo("group_call_host");
        assertThat(sent.body().path("name").asString()).isEqualTo("Ana Docente");
        assertThat(sent.body().has("picture")).isFalse();
        assertThat(Instant.parse(sent.body().path("token").path("expires_on").asString())).isEqualTo(expires);
    }

    @Test
    void recordingNotFoundIsEmpty() {
        UUID known = UUID.randomUUID();
        fake.setRecording(known, new RecordingStatus(known, "UPLOADED", "p_sala_1.mp4", 1234L, 61, Instant.parse("2026-11-03T10:00:00Z"),
                Instant.parse("2026-11-03T10:01:01Z"), "https://dl.example/x.mp4", Instant.parse("2026-11-10T10:00:00Z")));

        assertThat(client.recording(config, UUID.randomUUID())).isEqualTo(Optional.empty());
        RecordingStatus r = client.recording(config, known).orElseThrow();
        assertThat(r.status()).isEqualTo("UPLOADED");
        assertThat(r.outputFileName()).isEqualTo("p_sala_1.mp4");
        assertThat(r.fileSize()).isEqualTo(1234L);
        assertThat(r.durationSeconds()).isEqualTo(61);
        assertThat(r.stoppedTime()).isEqualTo(Instant.parse("2026-11-03T10:01:01Z"));
        assertThat(r.downloadUrl()).isEqualTo("https://dl.example/x.mp4");
        assertThat(r.downloadUrlExpiry()).isEqualTo(Instant.parse("2026-11-10T10:00:00Z"));
    }

    @Test
    void serverErrorIsTransientAndCarriesNoBody() {
        fake.failNextWith(500);

        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", 3600, "p_", "t/e")))
                .isInstanceOfSatisfying(RealtimeKitException.class, e -> {
                    assertThat(e.isTransient()).isTrue();
                    assertThat(e.status()).isEqualTo(500);
                    assertThat(e.getMessage()).doesNotContain("secret");
                });
    }

    @Test
    void validationErrorKeepsOnlyFieldAndCodeNeverMessagesOrValues() {
        fake.failNextWith(400, "{\"success\":false,\"error\":{\"code\":400,\"message\":\"Request validation failed\",\"details\":["
                + "{\"field\":\"recording_config.storage_config.type\",\"code\":\"invalid_enum_value\",\"message\":\"received 'inbox-secret-key'\"},"
                + "{\"field\":\"bad field with spaces\",\"code\":\"custom\",\"message\":\"x\"},"
                + "{\"field\":\"recording_config.storage_config\",\"code\":\"unrecognized_keys\",\"message\":\"Unrecognized key(s): 'accountId'\"}]}}");

        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", 3600, "p_", "t/e")))
                .isInstanceOfSatisfying(RealtimeKitException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.getMessage()).isEqualTo("RealtimeKit: http (HTTP 400) [recording_config.storage_config.type:invalid_enum_value, "
                            + "recording_config.storage_config:unrecognized_keys]");
                    assertThat(e.getMessage()).doesNotContain("inbox-secret-key").doesNotContain("accountId");
                });
    }

    @Test
    void errorWithoutParsableBodyHasNoDetail() {
        fake.failNextWith(400, "no es json");

        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", 3600, "p_", "t/e")))
                .isInstanceOfSatisfying(RealtimeKitException.class, e -> assertThat(e.getMessage()).isEqualTo("RealtimeKit: http (HTTP 400)"));
    }

    @Test
    void clientErrorIsNotTransient() {
        fake.failNextWith(400);

        assertThatThrownBy(() -> client.createMeeting(config, new CreateMeeting("Clase", 3600, "p_", "t/e")))
                .isInstanceOfSatisfying(RealtimeKitException.class, e -> assertThat(e.isTransient()).isFalse());
        assertThat(new RealtimeKitException(429, "http").isTransient()).isTrue();
        assertThat(new RealtimeKitException(0, "timeout").isTransient()).isTrue();
    }

    @Test
    void probeIsTrueOnPresets200AndFalseWhenRejected() {
        assertThat(client.probe(config)).isTrue();
        fake.failNextWith(403);
        assertThat(client.probe(config)).isFalse();
    }

    @Test
    void fakeSignatureVerifiesWithPublishedKeyUntilRotated() throws Exception {
        byte[] body = "{\"event\":\"recording.statusUpdate\"}".getBytes(StandardCharsets.UTF_8);
        String signature = fake.sign(body);

        assertThat(verifies(fetchPublicKey(), body, signature)).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(1);
        fake.rotateKeys();
        assertThat(verifies(fetchPublicKey(), body, signature)).isFalse();
        assertThat(verifies(fetchPublicKey(), body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(3);
    }

    private PublicKey fetchPublicKey() throws Exception {
        try (HttpClient h = HttpClient.newHttpClient()) {
            String json = h.send(HttpRequest.newBuilder(URI.create(fake.webhookKeysUrl())).build(), HttpResponse.BodyHandlers.ofString()).body();
            String pem = JsonMapper.builder().build().readTree(json).path("data").path("publicKey").asString();
            byte[] der = Base64.getMimeDecoder().decode(pem.replace("-----BEGIN PUBLIC KEY-----", "").replace("-----END PUBLIC KEY-----", ""));
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        }
    }

    private static boolean verifies(PublicKey key, byte[] body, String signature) throws Exception {
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initVerify(key);
        s.update(body);
        return s.verify(Base64.getDecoder().decode(signature));
    }
}
