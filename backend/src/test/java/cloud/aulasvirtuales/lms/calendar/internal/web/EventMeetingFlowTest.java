package cloud.aulasvirtuales.lms.calendar.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.calendar.internal.CalendarClock;
import cloud.aulasvirtuales.lms.calendar.internal.EventStore;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfigProvider;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

/** Eventos con reunión en la plataforma (proveedor REALTIMEKIT): reglas de alta y edición, URL fijada por el servidor y ventana de entrada. */
class EventMeetingFlowTest extends AbstractIntegrationTest {
    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired Environment env;
    @Autowired EventStore eventStore;
    @Autowired TransactionTemplate tx;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired NexoraClient nexoraClient;
    @Autowired NexoraConfigProvider nexoraConfig;
    // Reloj fijo, un día antes de la clase del 3 de noviembre.
    @MockitoBean CalendarClock clock;
    TestFixtures.ProvisionedTenant t; TenantApi api; String teacher, student, courseId;

    static final String PLATFORM_MEETING = """
            {"title":"Clase en vivo","description":"","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","meetingProvider":"PLATFORM"}""";

    static final String MEETING = """
            {"title":"Clase en vivo","description":"","startsAt":"2026-11-03T15:00:00Z","durationMinutes":60,
             "timezone":"America/Guayaquil","locationKind":"ONLINE","meetingProvider":"REALTIMEKIT"}""";

    @BeforeEach
    void seed() {
        when(clock.now()).thenReturn(Instant.parse("2026-11-02T15:00:00Z"));
        t = fixtures.provision("meet");
        api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MEET1\",\"fullName\":\"Reuniones 1\"}"), "$.id");
        UUID teacherId = UUID.fromString(api.createUser(admin, "profe"));
        UUID studentId = UUID.fromString(api.createUser(admin, "alumna"));
        enrol(teacherId, "teacher");
        enrol(studentId, "student");
        teacher = api.login("profe", "ClaveUser123");
        student = api.login("alumna", "ClaveUser123");
        superuser(j -> j.update("INSERT INTO tenant_quota(tenant_id, meetings_enabled) VALUES (?, true) "
                + "ON CONFLICT (tenant_id) DO UPDATE SET meetings_enabled = true", t.tenantId()));
    }

    @AfterEach
    void cleanUp() {
        UUID root = BunnyTestSettings.rootId(dataSource);
        settings.clear(root, SettingKeys.MEETINGS_PROVIDER);
        for (String k : SettingKeys.NEXORA) settings.clear(root, k);
        if (t == null) return;
        superuser(j -> j.update("DELETE FROM tenant WHERE id = ?", t.tenantId()));
    }

    private void enrol(UUID userId, String role) {
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    private void superuser(Consumer<JdbcTemplate> work) {
        var ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password"), true);
        try {
            work.accept(new JdbcTemplate(ds));
        } finally {
            ds.destroy();
        }
    }

    /** Connects Nexora (pointing at the fake) the way the superadmin would: key saved and "Conectar" pressed. */
    private void configureNexora() {
        settings.update(BunnyTestSettings.rootId(dataSource), FakeNexora.get().connectedSettings());
    }

    private void tenantProvider(String provider) {
        superuser(j -> j.update("UPDATE tenant_quota SET meetings_provider = ? WHERE tenant_id = ?", provider, t.tenantId()));
    }

    private String storedProvider(String eventId) {
        String[] out = new String[1];
        superuser(j -> out[0] = j.queryForObject("SELECT meeting_provider FROM event WHERE id = ?", String.class, UUID.fromString(eventId)));
        return out[0];
    }

    private String meetingRefOf(String eventId) {
        String[] out = new String[1];
        superuser(j -> out[0] = j.queryForObject("SELECT meeting_ref FROM event WHERE id = ?", String.class, UUID.fromString(eventId)));
        return out[0];
    }

    /** Series of three daily REALTIMEKIT occurrences; returns their ids in date order. */
    private List<String> realtimeKitSeries() {
        assertThat(api.post(teacher, events(), MEETING.replace("}", ",\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}}"))).hasStatus(201);
        List<String> ids = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z"), "$.events[*].id");
        assertThat(ids).hasSize(3);
        return ids;
    }

    private String events() { return "/api/tenant/courses/" + courseId + "/events"; }

    private UUID meetingIdOf(String eventId) {
        UUID[] out = new UUID[1];
        superuser(j -> out[0] = j.queryForObject("SELECT meeting_id FROM event WHERE id = ?", UUID.class, UUID.fromString(eventId)));
        return out[0];
    }

    @Test
    void createPlatformMeetingSetsLocationUrl() {
        var r = api.post(teacher, events(), MEETING);
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.id");
        assertThat(TenantApi.<String>json(r, "$.locationUrl")).isEqualTo("https://" + t.host() + "/meet/" + id);
        assertThat(TenantApi.<String>json(r, "$.locationKind")).isEqualTo("ONLINE");
        assertThat(TenantApi.<String>json(r, "$.meeting.provider")).isEqualTo("REALTIMEKIT");
        assertThat(TenantApi.<Boolean>json(r, "$.meeting.joinable")).isFalse();
        assertThat(TenantApi.<Boolean>json(r, "$.meeting.live")).isFalse();
        assertThat(TenantApi.<String>json(r, "$.meeting.opensAt")).isEqualTo("2026-11-03T14:45:00Z");
        assertThat(TenantApi.<String>json(r, "$.meeting.closesAt")).isEqualTo("2026-11-03T18:00:00Z");
        assertThat(TenantApi.body(r)).doesNotContain("meetingId", "meetingLiveSince");
        // una URL enviada se ignora
        var ignored = api.post(teacher, events(), MEETING.replace("\"meetingProvider\"", "\"locationUrl\":\"https://zoom.us/j/1\",\"meetingProvider\""));
        assertThat(ignored).hasStatus(201);
        assertThat(TenantApi.<String>json(ignored, "$.locationUrl")).isEqualTo("https://" + t.host() + "/meet/" + TenantApi.<String>json(ignored, "$.id"));
    }

    @Test
    void theMeetingIsJoinableOnlyInsideItsWindow() {
        String id = TenantApi.json(api.post(teacher, events(), MEETING), "$.id");
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T14:44:59Z"));
        assertThat(TenantApi.<Boolean>json(api.get(student, "/api/tenant/events/" + id), "$.meeting.joinable")).isFalse();
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T14:45:00Z"));
        assertThat(TenantApi.<Boolean>json(api.get(student, "/api/tenant/events/" + id), "$.meeting.joinable")).isTrue();
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T18:00:00Z"));
        assertThat(TenantApi.<Boolean>json(api.get(student, "/api/tenant/events/" + id), "$.meeting.joinable")).isTrue();
        when(clock.now()).thenReturn(Instant.parse("2026-11-03T18:00:01Z"));
        assertThat(TenantApi.<Boolean>json(api.get(student, "/api/tenant/events/" + id), "$.meeting.joinable")).isFalse();
    }

    @Test
    void platformMeetingRequiresOnline() {
        var r = api.post(teacher, events(), MEETING.replace("\"locationKind\":\"ONLINE\"", "\"locationKind\":\"IN_PERSON\",\"locationAddress\":\"Aula 1\""));
        assertThat(r).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("EVENT_LOCATION_INVALID");
        assertThat(api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "ZOOM")))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("EVENT_LOCATION_INVALID");
    }

    @Test
    void platformMeetingRequiresTenantSwitch() {
        superuser(j -> j.update("UPDATE tenant_quota SET meetings_enabled = false WHERE tenant_id = ?", t.tenantId()));
        assertThat(api.post(teacher, events(), MEETING)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_ENABLED");
    }

    @Test
    void seriesCopiesProviderToEveryOccurrence() {
        var r = api.post(teacher, events(), MEETING.replace("}", ",\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}}"));
        assertThat(r).hasStatus(201);
        var page = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z");
        assertThat(TenantApi.<List<String>>json(page, "$.events[*].meeting.provider")).containsExactly("REALTIMEKIT", "REALTIMEKIT", "REALTIMEKIT");
        List<String> ids = TenantApi.json(page, "$.events[*].id");
        List<String> urls = TenantApi.json(page, "$.events[*].locationUrl");
        assertThat(ids).hasSize(3).doesNotHaveDuplicates();
        for (int i = 0; i < 3; i++) assertThat(urls.get(i)).isEqualTo("https://" + t.host() + "/meet/" + ids.get(i));
    }

    @Test
    void editingTheWholeSeriesGivesEachOccurrenceItsOwnUrl() {
        String plain = MEETING.replace(",\"meetingProvider\":\"REALTIMEKIT\"", ",\"locationUrl\":\"https://zoom.us/j/1\"")
                .replace("}", ",\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}}");
        String first = TenantApi.json(api.post(teacher, events(), plain), "$.id");
        assertThat(api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL", "{\"meetingProvider\":\"REALTIMEKIT\"}")).hasStatusOk();
        var page = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z");
        List<String> ids = TenantApi.json(page, "$.events[*].id");
        List<String> urls = TenantApi.json(page, "$.events[*].locationUrl");
        assertThat(TenantApi.<List<String>>json(page, "$.events[*].meeting.provider")).containsExactly("REALTIMEKIT", "REALTIMEKIT", "REALTIMEKIT");
        for (int i = 0; i < 3; i++) assertThat(urls.get(i)).isEqualTo("https://" + t.host() + "/meet/" + ids.get(i));
        // y quitarlo de toda la serie exige una URL que se aplica a todas
        assertThat(api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL", "{\"meetingProvider\":\"\"}")).hasStatus(422);
        assertThat(api.patch(teacher, "/api/tenant/events/" + first + "?scope=ALL", "{\"meetingProvider\":\"\",\"locationUrl\":\"https://zoom.us/j/2\"}")).hasStatusOk();
        page = api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z");
        assertThat(TenantApi.<List<String>>json(page, "$.events[*].locationUrl")).containsOnly("https://zoom.us/j/2");
        assertThat(TenantApi.<List<Object>>json(page, "$.events[?(@.meeting != null)]")).isEmpty();
    }

    @Test
    void movingTheEventDropsTheMeeting() {
        String id = TenantApi.json(api.post(teacher, events(), MEETING), "$.id");
        UUID meeting = UUID.randomUUID();
        superuser(j -> j.update("UPDATE event SET meeting_id = ? WHERE id = ?", meeting, UUID.fromString(id)));
        assertThat(api.patch(teacher, "/api/tenant/events/" + id, "{\"title\":\"Otro título\"}")).hasStatusOk();
        assertThat(meetingIdOf(id)).isEqualTo(meeting);
        var moved = api.patch(teacher, "/api/tenant/events/" + id, "{\"startsAt\":\"2026-11-03T16:00:00Z\"}");
        assertThat(moved).hasStatusOk();
        assertThat(meetingIdOf(id)).isNull();
        // la URL de la plataforma no cambia al mover el evento
        assertThat(TenantApi.<String>json(moved, "$.locationUrl")).isEqualTo("https://" + t.host() + "/meet/" + id);
        // cambiar la duración también la descarta
        superuser(j -> j.update("UPDATE event SET meeting_id = ? WHERE id = ?", meeting, UUID.fromString(id)));
        assertThat(api.patch(teacher, "/api/tenant/events/" + id, "{\"durationMinutes\":90}")).hasStatusOk();
        assertThat(meetingIdOf(id)).isNull();
    }

    @Test
    void removingTheProviderRequiresAUrl() {
        String id = TenantApi.json(api.post(teacher, events(), MEETING), "$.id");
        UUID meeting = UUID.randomUUID();
        superuser(j -> j.update("UPDATE event SET meeting_id = ? WHERE id = ?", meeting, UUID.fromString(id)));
        assertThat(api.patch(teacher, "/api/tenant/events/" + id, "{\"meetingProvider\":\"\"}"))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("EVENT_LOCATION_REQUIRED");
        assertThat(meetingIdOf(id)).isEqualTo(meeting);
        var r = api.patch(teacher, "/api/tenant/events/" + id, "{\"meetingProvider\":\"\",\"locationUrl\":\"https://zoom.us/j/9\"}");
        assertThat(r).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.locationUrl")).isEqualTo("https://zoom.us/j/9");
        assertThat(TenantApi.<Object>json(r, "$.meeting")).isNull();
        assertThat(meetingIdOf(id)).isNull();
    }

    @Test
    void eventWithoutProviderHasNoMeeting() {
        var r = api.post(teacher, events(), MEETING.replace(",\"meetingProvider\":\"REALTIMEKIT\"", ",\"locationUrl\":\"https://zoom.us/j/1\""));
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<Object>json(r, "$.meeting")).isNull();
        // ni «null» ni ausente cambian el proveedor al editar; añadirlo a un evento existente fija la URL de la plataforma
        String id = TenantApi.json(r, "$.id");
        var added = api.patch(teacher, "/api/tenant/events/" + id, "{\"meetingProvider\":\"REALTIMEKIT\"}");
        assertThat(added).hasStatusOk();
        assertThat(TenantApi.<String>json(added, "$.locationUrl")).isEqualTo("https://" + t.host() + "/meet/" + id);
        assertThat(api.patch(teacher, "/api/tenant/events/" + id, "{\"title\":\"X\"}")).hasStatusOk();
        assertThat(TenantApi.<String>json(api.get(student, "/api/tenant/events/" + id), "$.meeting.provider")).isEqualTo("REALTIMEKIT");
    }

    @Test
    void createWithPlatformUsesTenantOverrideNexora() {
        configureNexora();
        tenantProvider("NEXORA");
        var r = api.post(teacher, events(), PLATFORM_MEETING);
        assertThat(r).hasStatus(201);
        String id = TenantApi.json(r, "$.id");
        assertThat(TenantApi.<String>json(r, "$.meeting.provider")).isEqualTo("NEXORA");
        assertThat(TenantApi.<String>json(r, "$.locationUrl")).isEqualTo("https://" + t.host() + "/meet/" + id);
        assertThat(storedProvider(id)).isEqualTo("NEXORA");
        // the override wins over the platform setting
        settings.update(BunnyTestSettings.rootId(dataSource), Map.of(SettingKeys.MEETINGS_PROVIDER, "REALTIMEKIT"));
        assertThat(storedProvider(TenantApi.json(api.post(teacher, events(), PLATFORM_MEETING), "$.id"))).isEqualTo("NEXORA");
    }

    @Test
    void createWithPlatformDefaultsToRealtimeKitUntilPlatformSwitches() {
        var first = api.post(teacher, events(), PLATFORM_MEETING);
        assertThat(first).hasStatus(201);
        assertThat(TenantApi.<String>json(first, "$.meeting.provider")).isEqualTo("REALTIMEKIT");
        configureNexora();
        settings.update(BunnyTestSettings.rootId(dataSource), Map.of(SettingKeys.MEETINGS_PROVIDER, "NEXORA"));
        var second = api.post(teacher, events(), PLATFORM_MEETING);
        assertThat(second).hasStatus(201);
        assertThat(TenantApi.<String>json(second, "$.meeting.provider")).isEqualTo("NEXORA");
        assertThat(storedProvider(TenantApi.json(second, "$.id"))).isEqualTo("NEXORA");
        // an institution pinned to REALTIMEKIT is not moved by the platform switch
        tenantProvider("REALTIMEKIT");
        assertThat(TenantApi.<String>json(api.post(teacher, events(), PLATFORM_MEETING), "$.meeting.provider")).isEqualTo("REALTIMEKIT");
    }

    @Test
    void createWithNexoraWithoutConfigurationIs409NotConfigured() {
        tenantProvider("NEXORA");
        assertThat(api.post(teacher, events(), PLATFORM_MEETING)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        assertThat(api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "NEXORA"))).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        // adding it to an existing event without a provider is refused too
        String id = TenantApi.json(api.post(teacher, events(), MEETING.replace(",\"meetingProvider\":\"REALTIMEKIT\"", ",\"locationUrl\":\"https://zoom.us/j/1\"")), "$.id");
        assertThat(api.patch(teacher, "/api/tenant/events/" + id, "{\"meetingProvider\":\"PLATFORM\"}")).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        assertThat(storedProvider(id)).isNull();
    }

    @Test
    void createWithNexoraKeyButNotConnectedIs409NotConfigured() {
        // the key is saved but "Conectar" was never pressed: no webhook would ever arrive
        settings.update(BunnyTestSettings.rootId(dataSource), FakeNexora.get().keyOnlySettings());
        tenantProvider("NEXORA");
        assertThat(api.post(teacher, events(), PLATFORM_MEETING)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        assertThat(api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "NEXORA"))).hasStatus(409)
                .bodyJson().extractingPath("$.code").isEqualTo("MEETINGS_NOT_CONFIGURED");
        configureNexora();
        assertThat(api.post(teacher, events(), PLATFORM_MEETING)).hasStatus(201);
    }

    @Test
    void explicitNexoraRefusedWhileTheInstitutionIsOnRealtimeKit() {
        configureNexora();
        tenantProvider("REALTIMEKIT");
        assertThat(api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "NEXORA"))).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        String id = TenantApi.json(api.post(teacher, events(), MEETING), "$.id");
        assertThat(api.patch(teacher, "/api/tenant/events/" + id, "{\"meetingProvider\":\"NEXORA\"}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(storedProvider(id)).isEqualTo("REALTIMEKIT");
        // an event that already is NEXORA (assigned before the institution moved back) may keep saying so
        superuser(j -> j.update("UPDATE event SET meeting_provider = 'NEXORA', meeting_id = NULL WHERE id = ?", UUID.fromString(id)));
        assertThat(api.patch(teacher, "/api/tenant/events/" + id, "{\"title\":\"Sigue\",\"meetingProvider\":\"NEXORA\"}")).hasStatusOk();
        assertThat(storedProvider(id)).isEqualTo("NEXORA");
        // and the platform default does not count as the institution's provider once the institution is pinned
        settings.update(BunnyTestSettings.rootId(dataSource), Map.of(SettingKeys.MEETINGS_PROVIDER, "NEXORA"));
        assertThat(api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "NEXORA"))).hasStatus(422);
        // with the institution on NEXORA it is accepted
        tenantProvider("NEXORA");
        assertThat(api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "NEXORA"))).hasStatus(201);
    }

    @Test
    void existingRealtimeKitEventKeepsProviderAfterSwitch() {
        String id = TenantApi.json(api.post(teacher, events(), PLATFORM_MEETING), "$.id");
        assertThat(storedProvider(id)).isEqualTo("REALTIMEKIT");
        configureNexora();
        tenantProvider("NEXORA");
        // editing it, even asking for PLATFORM again, does not rewrite it
        assertThat(api.patch(teacher, "/api/tenant/events/" + id, "{\"title\":\"Otro\",\"meetingProvider\":\"PLATFORM\"}")).hasStatusOk();
        assertThat(storedProvider(id)).isEqualTo("REALTIMEKIT");
        assertThat(TenantApi.<String>json(api.get(student, "/api/tenant/events/" + id), "$.meeting.provider")).isEqualTo("REALTIMEKIT");
        // an event with no meeting that gets one now takes the current provider
        String plain = TenantApi.json(api.post(teacher, events(), MEETING.replace(",\"meetingProvider\":\"REALTIMEKIT\"", ",\"locationUrl\":\"https://zoom.us/j/1\"")), "$.id");
        var added = api.patch(teacher, "/api/tenant/events/" + plain, "{\"meetingProvider\":\"PLATFORM\"}");
        assertThat(added).hasStatusOk();
        assertThat(TenantApi.<String>json(added, "$.meeting.provider")).isEqualTo("NEXORA");
        assertThat(storedProvider(plain)).isEqualTo("NEXORA");
        // and an event that is NEXORA stays editable after Nexora is disconnected
        for (String k : SettingKeys.NEXORA) settings.clear(BunnyTestSettings.rootId(dataSource), k);
        assertThat(api.patch(teacher, "/api/tenant/events/" + plain, "{\"title\":\"Sigue\",\"meetingProvider\":\"PLATFORM\"}")).hasStatusOk();
        assertThat(storedProvider(plain)).isEqualTo("NEXORA");
    }

    @Test
    void explicitProviderChangeClearsTheMeetingAndPlatformKeepsIt() {
        configureNexora();
        tenantProvider("NEXORA");
        String id = TenantApi.json(api.post(teacher, events(), MEETING), "$.id");
        UUID meeting = UUID.randomUUID();
        superuser(j -> j.update("UPDATE event SET meeting_id = ? WHERE id = ?", meeting, UUID.fromString(id)));
        String url = "/api/tenant/events/" + id;
        // PLATFORM on an event that already has a provider keeps provider and meeting, even though the institution is now NEXORA
        assertThat(api.patch(teacher, url, "{\"title\":\"A\",\"meetingProvider\":\"PLATFORM\"}")).hasStatusOk();
        assertThat(storedProvider(id)).isEqualTo("REALTIMEKIT");
        assertThat(meetingIdOf(id)).isEqualTo(meeting);
        // asking for the same provider explicitly is not a change
        assertThat(api.patch(teacher, url, "{\"meetingProvider\":\"REALTIMEKIT\"}")).hasStatusOk();
        assertThat(meetingIdOf(id)).isEqualTo(meeting);
        // an explicit change to NEXORA drops the RealtimeKit meeting (the next entry creates the Nexora one)
        assertThat(api.patch(teacher, url, "{\"meetingProvider\":\"NEXORA\"}")).hasStatusOk();
        assertThat(storedProvider(id)).isEqualTo("NEXORA");
        assertThat(meetingIdOf(id)).isNull();
        assertThat(meetingRefOf(id)).isNull();
        // a Nexora event with its meeting keeps both under PLATFORM
        String ref = "mtg_0123456789ABCDEFGHJKMNPQRS";
        superuser(j -> j.update("UPDATE event SET meeting_id = id, meeting_ref = ? WHERE id = ?", ref, UUID.fromString(id)));
        assertThat(api.patch(teacher, url, "{\"title\":\"B\",\"meetingProvider\":\"PLATFORM\"}")).hasStatusOk();
        assertThat(storedProvider(id)).isEqualTo("NEXORA");
        assertThat(meetingIdOf(id)).isEqualTo(UUID.fromString(id));
        assertThat(meetingRefOf(id)).isEqualTo(ref);
        // and an explicit change back to REALTIMEKIT clears both
        assertThat(api.patch(teacher, url, "{\"meetingProvider\":\"REALTIMEKIT\"}")).hasStatusOk();
        assertThat(storedProvider(id)).isEqualTo("REALTIMEKIT");
        assertThat(meetingIdOf(id)).isNull();
        assertThat(meetingRefOf(id)).isNull();
    }

    /** Series with mixed providers: #1 REALTIMEKIT (the one edited), #2 NEXORA with a meeting, #3 no provider; the institution is on NEXORA. */
    private List<String> mixedSeries() {
        List<String> ids = realtimeKitSeries();
        configureNexora();
        tenantProvider("NEXORA");
        superuser(j -> {
            j.update("UPDATE event SET meeting_id = ? WHERE id = ?", UUID.randomUUID(), UUID.fromString(ids.get(0)));
            j.update("UPDATE event SET meeting_provider = 'NEXORA', meeting_id = id, meeting_ref = ? WHERE id = ?", "mtg_0123456789ABCDEFGHJKMNPQRS", UUID.fromString(ids.get(1)));
            j.update("UPDATE event SET meeting_provider = NULL, meeting_id = NULL, location_url = 'https://zoom.us/j/1' WHERE id = ?", UUID.fromString(ids.get(2)));
        });
        return ids;
    }

    @Test
    void platformOnAWholeSeriesKeepsExistingProvidersAndGivesTheCurrentOneToTheRest() {
        List<String> ids = mixedSeries();
        UUID firstMeeting = meetingIdOf(ids.get(0));
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=ALL", "{\"title\":\"Serie\",\"meetingProvider\":\"PLATFORM\"}")).hasStatusOk();
        assertThat(storedProvider(ids.get(0))).isEqualTo("REALTIMEKIT");
        assertThat(storedProvider(ids.get(1))).isEqualTo("NEXORA");
        assertThat(storedProvider(ids.get(2))).isEqualTo("NEXORA");
        // the occurrences that kept their provider kept their meeting; the one that adopted it has none yet and its own URL
        assertThat(meetingIdOf(ids.get(0))).isEqualTo(firstMeeting);
        assertThat(meetingIdOf(ids.get(1))).isEqualTo(UUID.fromString(ids.get(1)));
        assertThat(meetingRefOf(ids.get(1))).isEqualTo("mtg_0123456789ABCDEFGHJKMNPQRS");
        assertThat(meetingIdOf(ids.get(2))).isNull();
        var third = api.get(student, "/api/tenant/events/" + ids.get(2));
        assertThat(TenantApi.<String>json(third, "$.locationUrl")).isEqualTo("https://" + t.host() + "/meet/" + ids.get(2));
        assertThat(TenantApi.<String>json(third, "$.title")).isEqualTo("Serie");
        assertThat(TenantApi.<String>json(api.get(student, "/api/tenant/events/" + ids.get(1)), "$.title")).isEqualTo("Serie");
    }

    @Test
    void platformOnOneOccurrenceTouchesOnlyThatOne() {
        List<String> ids = mixedSeries();
        UUID firstMeeting = meetingIdOf(ids.get(0));
        // the occurrence with a provider keeps it and its meeting
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=THIS", "{\"title\":\"Solo esta\",\"meetingProvider\":\"PLATFORM\"}")).hasStatusOk();
        assertThat(storedProvider(ids.get(0))).isEqualTo("REALTIMEKIT");
        assertThat(meetingIdOf(ids.get(0))).isEqualTo(firstMeeting);
        assertThat(storedProvider(ids.get(1))).isEqualTo("NEXORA");
        assertThat(storedProvider(ids.get(2))).isNull();
        // the one with none adopts the current provider; the others are left alone
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(2) + "?scope=THIS", "{\"meetingProvider\":\"PLATFORM\"}")).hasStatusOk();
        assertThat(storedProvider(ids.get(2))).isEqualTo("NEXORA");
        assertThat(storedProvider(ids.get(0))).isEqualTo("REALTIMEKIT");
        assertThat(meetingIdOf(ids.get(0))).isEqualTo(firstMeeting);
        assertThat(meetingRefOf(ids.get(1))).isEqualTo("mtg_0123456789ABCDEFGHJKMNPQRS");
    }

    @Test
    void explicitProviderOnAWholeSeriesAppliesToEveryOccurrenceAndDropsTheirMeetings() {
        List<String> ids = mixedSeries();
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=ALL", "{\"meetingProvider\":\"NEXORA\"}")).hasStatusOk();
        for (String id : ids) assertThat(storedProvider(id)).isEqualTo("NEXORA");
        // #1 changed provider: its RealtimeKit meeting is gone; #2 was already NEXORA and keeps its own
        assertThat(meetingIdOf(ids.get(0))).isNull();
        assertThat(meetingRefOf(ids.get(1))).isEqualTo("mtg_0123456789ABCDEFGHJKMNPQRS");
        assertThat(meetingIdOf(ids.get(2))).isNull();
    }

    @Test
    void explicitRealtimeKitStillAccepted() {
        configureNexora();
        tenantProvider("NEXORA");
        var r = api.post(teacher, events(), MEETING);
        assertThat(r).hasStatus(201);
        assertThat(TenantApi.<String>json(r, "$.meeting.provider")).isEqualTo("REALTIMEKIT");
        assertThat(storedProvider(TenantApi.json(r, "$.id"))).isEqualTo("REALTIMEKIT");
    }

    @Test
    void storeMeetingMethodsAreConditional() {
        String id = TenantApi.json(api.post(teacher, events(), MEETING), "$.id");
        UUID event = UUID.fromString(id), first = UUID.randomUUID(), second = UUID.randomUUID();
        TenantContext.runAs(t.tenantId(), () -> {
            tx.executeWithoutResult(s -> {
                assertThat(eventStore.tryLockForMeeting(event)).isPresent();
                assertThat(eventStore.setMeeting(event, first)).isTrue();
                assertThat(eventStore.setMeeting(event, second)).isFalse();      // solo si no tenía
                assertThat(eventStore.find(event).orElseThrow().meetingId()).isEqualTo(first);
                assertThat(eventStore.setLive(first, Instant.parse("2026-11-03T15:01:00Z"))).isTrue();
                assertThat(eventStore.find(event).orElseThrow().meetingLiveSince()).isEqualTo(Instant.parse("2026-11-03T15:01:00Z"));
                assertThat(eventStore.setLive(second, Instant.now())).isFalse(); // reunión desconocida
                assertThat(eventStore.setLive(first, null)).isTrue();
                assertThat(eventStore.find(event).orElseThrow().meetingLiveSince()).isNull();
                assertThat(eventStore.clearMeeting(event)).isTrue();
                assertThat(eventStore.clearMeeting(event)).isFalse();
                assertThat(eventStore.find(event).orElseThrow().meetingId()).isNull();
            });
        });
    }

    @Test
    void liveFlagComesFromMeetingLiveSince() {
        String id = TenantApi.json(api.post(teacher, events(), MEETING), "$.id");
        superuser(j -> j.update("UPDATE event SET meeting_live_since = now() WHERE id = ?", UUID.fromString(id)));
        assertThat(TenantApi.<Boolean>json(api.get(student, "/api/tenant/events/" + id), "$.meeting.live")).isTrue();
    }

    @Test
    void calendarPageExposesMeetingsEnabled() {
        String range = "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z";
        assertThat(TenantApi.<Boolean>json(api.get(student, range), "$.meetingsEnabled")).isTrue();
        assertThat(TenantApi.<Boolean>json(api.get(student, "/api/tenant/courses/" + courseId + "/calendar/upcoming"), "$.meetingsEnabled")).isTrue();
        superuser(j -> j.update("UPDATE tenant_quota SET meetings_enabled = false WHERE tenant_id = ?", t.tenantId()));
        assertThat(TenantApi.<Boolean>json(api.get(student, range), "$.meetingsEnabled")).isFalse();
    }

    // --- discarding a Nexora meeting ends or deletes it in Nexora, best effort (spec 2026-12-06 §4.3) ---

    /** A NEXORA event whose meeting really exists in the fake (meeting_id = event id, meeting_ref = Nexora's id); returns the ref. */
    private String nexoraEventWithMeeting(String[] idOut) {
        configureNexora();
        tenantProvider("NEXORA");
        FakeNexora.get().reset();
        String id = TenantApi.json(api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "NEXORA")), "$.id");
        String ref = nexoraClient.createMeeting(nexoraConfig.require(), new NexoraClient.CreateMeeting("Clase en vivo", null));
        superuser(j -> j.update("UPDATE event SET meeting_id = id, meeting_ref = ? WHERE id = ?", ref, UUID.fromString(id)));
        idOut[0] = id;
        return ref;
    }

    private boolean nexoraReceived(String method, String path) {
        return FakeNexora.get().requests().stream().anyMatch(r -> r.method().equals(method) && r.path().equals(path));
    }

    @Test
    void changingStartDiscardsNexoraMeetingAndDeletesItRemotely() {
        String[] id = new String[1];
        String ref = nexoraEventWithMeeting(id);
        assertThat(api.patch(teacher, "/api/tenant/events/" + id[0], "{\"title\":\"Otro título\"}")).hasStatusOk();
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + ref)).isFalse();   // nothing that touches the window
        assertThat(api.patch(teacher, "/api/tenant/events/" + id[0], "{\"startsAt\":\"2026-11-03T16:00:00Z\"}")).hasStatusOk();
        assertThat(meetingIdOf(id[0])).isNull();
        assertThat(meetingRefOf(id[0])).isNull();
        // deleted, not just ended: the old tokens stop working and the class cannot split across two rooms
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + ref)).isTrue();
    }

    @Test
    void changingTheProviderDeletesTheDiscardedNexoraMeetingRemotely() {
        String[] id = new String[1];
        String ref = nexoraEventWithMeeting(id);
        assertThat(api.patch(teacher, "/api/tenant/events/" + id[0], "{\"meetingProvider\":\"REALTIMEKIT\"}")).hasStatusOk();
        assertThat(meetingRefOf(id[0])).isNull();
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + ref)).isTrue();
    }

    @Test
    void changingStartSurvivesNexoraDown() {
        String[] id = new String[1];
        String ref = nexoraEventWithMeeting(id);
        FakeNexora.get().failNextWith(503, "UNAVAILABLE");
        assertThat(api.patch(teacher, "/api/tenant/events/" + id[0], "{\"durationMinutes\":90}")).hasStatusOk();
        assertThat(meetingIdOf(id[0])).isNull();
        assertThat(meetingRefOf(id[0])).isNull();
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + ref)).isTrue();
        // Nexora disconnected meanwhile: the event is still saved, and nothing is sent
        String ref2 = nexoraClient.createMeeting(nexoraConfig.require(), new NexoraClient.CreateMeeting("Clase en vivo", null));
        superuser(j -> j.update("UPDATE event SET meeting_id = id, meeting_ref = ? WHERE id = ?", ref2, UUID.fromString(id[0])));
        for (String k : SettingKeys.NEXORA) settings.clear(BunnyTestSettings.rootId(dataSource), k);
        assertThat(api.patch(teacher, "/api/tenant/events/" + id[0], "{\"startsAt\":\"2026-11-03T17:00:00Z\"}")).hasStatusOk();
        assertThat(meetingRefOf(id[0])).isNull();
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + ref2)).isFalse();
    }

    @Test
    void deletingEventDeletesRemoteMeeting() {
        String[] id = new String[1];
        String ref = nexoraEventWithMeeting(id);
        assertThat(api.delete(teacher, "/api/tenant/events/" + id[0])).hasStatus(204);
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + ref)).isTrue();
        // Nexora down: the event is deleted anyway
        String[] other = new String[1];
        String ref2 = nexoraEventWithMeeting(other);
        FakeNexora.get().failNextWith(500, "INTERNAL");
        assertThat(api.delete(teacher, "/api/tenant/events/" + other[0])).hasStatus(204);
        assertThat(api.get(teacher, "/api/tenant/events/" + other[0])).hasStatus(404);
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + ref2)).isTrue();
    }

    @Test
    void deletingAWholeSeriesDeletesTheRemoteMeetingsOfItsOccurrences() {
        configureNexora();
        tenantProvider("NEXORA");
        FakeNexora.get().reset();
        assertThat(api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "NEXORA")
                .replace("}", ",\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}}"))).hasStatus(201);
        List<String> ids = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z"), "$.events[*].id");
        assertThat(ids).hasSize(3);
        String a = nexoraClient.createMeeting(nexoraConfig.require(), new NexoraClient.CreateMeeting("A", null));
        String b = nexoraClient.createMeeting(nexoraConfig.require(), new NexoraClient.CreateMeeting("B", null));
        superuser(j -> {
            j.update("UPDATE event SET meeting_id = id, meeting_ref = ? WHERE id = ?", a, UUID.fromString(ids.get(0)));
            j.update("UPDATE event SET meeting_id = id, meeting_ref = ? WHERE id = ?", b, UUID.fromString(ids.get(2)));
        });
        assertThat(api.delete(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=ALL")).hasStatus(204);
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + a)).isTrue();
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + b)).isTrue();
    }

    @Test
    void regeneratingASeriesDeletesTheRemoteMeetingsOfTheDroppedOccurrences() {
        configureNexora();
        tenantProvider("NEXORA");
        FakeNexora.get().reset();
        assertThat(api.post(teacher, events(), MEETING.replace("REALTIMEKIT", "NEXORA")
                .replace("}", ",\"recurrence\":{\"freq\":\"DAILY\",\"interval\":1,\"count\":3}}"))).hasStatus(201);
        List<String> ids = TenantApi.json(api.get(student, "/api/tenant/calendar?from=2026-11-01T00:00:00Z&to=2026-11-30T00:00:00Z"), "$.events[*].id");
        String a = nexoraClient.createMeeting(nexoraConfig.require(), new NexoraClient.CreateMeeting("A", null));
        String b = nexoraClient.createMeeting(nexoraConfig.require(), new NexoraClient.CreateMeeting("B", null));
        superuser(j -> {
            j.update("UPDATE event SET meeting_id = id, meeting_ref = ? WHERE id = ?", a, UUID.fromString(ids.get(0)));
            j.update("UPDATE event SET meeting_id = id, meeting_ref = ? WHERE id = ?", b, UUID.fromString(ids.get(1)));
        });
        // moving the first one a day later regenerates the series from it: #1 is moved (its meeting discarded), #2 is deleted; both
        // meetings are deleted in Nexora
        assertThat(api.patch(teacher, "/api/tenant/events/" + ids.get(0) + "?scope=ALL", "{\"startsAt\":\"2026-11-04T15:00:00Z\"}")).hasStatusOk();
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + a)).isTrue();
        assertThat(nexoraReceived("DELETE", "/v1/meetings/" + b)).isTrue();
    }
}
