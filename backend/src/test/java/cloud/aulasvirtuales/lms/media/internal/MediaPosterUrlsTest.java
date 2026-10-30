package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import com.kiwikoders.video.PlaybackSigner;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Pósters firmados de los vídeos del servicio: URL estable por hora, solo VIDEO_SERVICE en READY, sin llamadas de red. */
class MediaPosterUrlsTest extends AbstractIntegrationTest {

    static final Pattern POSTER = Pattern.compile("^(http://127\\.0\\.0\\.1:\\d+/delivery)/p/(prj_[^/]+)/(\\d+)/([0-9a-f]{64})/(vid_[^/]+)/poster\\.jpg$");
    static final Instant T0 = Instant.parse("2026-10-29T10:20:30Z");

    @Autowired MediaService media;
    @Autowired Videos videos;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    final FakeVideoService service = FakeVideoService.get();
    TestFixtures.ProvisionedTenant t;
    UUID rootId;
    int seq;

    @BeforeEach
    void seed() {
        service.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        VideoServiceTestSettings.configure(settings, rootId, service.baseUrl());
        t = fixtures.provision("pst");
    }

    @AfterEach
    void clean() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            jdbc.update("DELETE FROM media_video WHERE tenant_id = ?", t.tenantId());
        });
        VideoServiceTestSettings.clear(settings, rootId);
    }

    UUID insert(String provider, String status) {
        UUID id = UUID.randomUUID();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            jdbc.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, declared_size_bytes, size_bytes) "
                    + "VALUES (?, ?, ?, ?, 'V', ?, 10, 10)", id, t.tenantId(), provider,
                    provider.equals("YOUTUBE") ? "dQw4w9WgXcQ" : "vid_0000000000000000000000000" + (seq++ % 10), status);
        });
        return id;
    }

    Map<UUID, String> posters(Instant now, UUID... ids) {
        return TenantContext.runAs(t.tenantId(), () -> media.posterUrls(List.of(ids), now));
    }

    @Test
    void urlHasTheDeliveryShapeAndAValidSignature() {
        UUID v = insert("VIDEO_SERVICE", "READY");
        String url = posters(T0, v).get(v);
        Matcher m = POSTER.matcher(url);
        assertThat(m.matches()).as(url).isTrue();
        long exp = Long.parseLong(m.group(3));
        assertThat(m.group(2)).isEqualTo(FakeVideoService.PROJECT_ID);
        assertThat(m.group(4)).isEqualTo(PlaybackSigner.sign(FakeVideoService.PLAYBACK_SECRET, m.group(5), exp));
    }

    @Test
    void sameUrlWithinTheHourAndDifferentTheNextOne() {
        UUID v = insert("VIDEO_SERVICE", "READY");
        String a = posters(T0, v).get(v);
        assertThat(posters(Instant.parse("2026-10-29T10:59:59Z"), v).get(v)).isEqualTo(a);
        assertThat(posters(Instant.parse("2026-10-29T11:00:00Z"), v).get(v)).isNotEqualTo(a);
    }

    @Test
    void expIsTheNextHourPlusPosterValidity() {
        UUID v = insert("VIDEO_SERVICE", "READY");
        Matcher m = POSTER.matcher(posters(T0, v).get(v));
        assertThat(m.matches()).isTrue();
        assertThat(Long.parseLong(m.group(3))).isEqualTo(Instant.parse("2026-10-29T11:00:00Z").plus(Duration.ofHours(3)).getEpochSecond());
    }

    @Test
    void expNeverExceedsTwentyFourHoursFromNow() {
        UUID v = insert("VIDEO_SERVICE", "READY");
        Instant now = Instant.parse("2026-10-29T10:59:59Z");
        for (Instant at : List.of(now, Instant.parse("2026-10-29T10:00:00Z"))) {
            Matcher m = POSTER.matcher(posters(at, v).get(v));
            assertThat(m.matches()).isTrue();
            assertThat(Long.parseLong(m.group(3))).isLessThanOrEqualTo(at.plus(Duration.ofHours(24)).getEpochSecond());
        }
    }

    @Test
    void validityOfTwentyThreeHoursAtTheTopOfTheHourIsClampedBelowTwentyFourHoursWithAMargin() {
        Instant top = Instant.parse("2026-10-29T10:00:00Z");   // sin clamp: exp = now + 1 h + 23 h = now + 24 h exacto
        assertThat(MediaService.posterExp(top, Duration.ofHours(23))).isEqualTo(top.plus(Duration.ofHours(24)).minusSeconds(60).getEpochSecond());
        assertThat(MediaService.posterExp(top, Duration.ofHours(23))).isLessThan(top.plus(Duration.ofHours(24)).getEpochSecond());
        // validez corta: el clamp no actúa
        assertThat(MediaService.posterExp(top, Duration.ofHours(3))).isEqualTo(top.plus(Duration.ofHours(4)).getEpochSecond());
        // PT23H a mitad de hora ya queda por debajo del tope sin recorte
        Instant mid = Instant.parse("2026-10-29T10:30:00Z");
        assertThat(MediaService.posterExp(mid, Duration.ofHours(23))).isEqualTo(Instant.parse("2026-10-30T10:00:00Z").getEpochSecond());
    }

    @Test
    void onlyVideoServiceVideosInReady() {
        UUID ready = insert("VIDEO_SERVICE", "READY");
        UUID processing = insert("VIDEO_SERVICE", "PROCESSING");
        UUID created = insert("VIDEO_SERVICE", "CREATED");
        UUID youtube = insert("YOUTUBE", "READY");
        UUID unknown = UUID.randomUUID();
        assertThat(posters(T0, ready, processing, created, youtube, unknown)).containsOnlyKeys(ready);
    }

    @Test
    void unconfiguredServiceGivesAnEmptyMapWithoutNetwork() {
        UUID v = insert("VIDEO_SERVICE", "READY");
        VideoServiceTestSettings.clear(settings, rootId);
        int before = service.requests().size();
        assertThat(posters(T0, v)).isEmpty();
        assertThat(service.requests()).hasSize(before);
    }

    @Test
    void publicApiMakesNoNetworkCallAndSignsWithTheCurrentHour() {
        UUID v = insert("VIDEO_SERVICE", "READY");
        int before = service.requests().size();
        Map<UUID, String> out = TenantContext.runAs(t.tenantId(), () -> videos.posterUrls(List.of(v)));
        assertThat(out).containsOnlyKeys(v);
        assertThat(service.requests()).hasSize(before);
    }

    @Test
    void emptyInputGivesAnEmptyMap() {
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.posterUrls(List.of()))).isEmpty();
    }
}
