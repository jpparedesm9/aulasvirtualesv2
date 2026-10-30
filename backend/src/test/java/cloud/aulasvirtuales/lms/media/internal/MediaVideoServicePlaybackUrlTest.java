package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.media.PlaybackUrl;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeVideoService;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.support.VideoServiceTestSettings;
import com.kiwikoders.video.EmbedOptions;
import com.kiwikoders.video.PlaybackGrant;
import com.kiwikoders.video.PlaybackSigner;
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

/**
 * La URL que acaba en el {@code src} del iframe (el {@code embedUrl} de la reproducción del servicio de vídeo) y el {@code base} de las
 * renovaciones, fijados frente al SDK: mismos bytes que {@link PlaybackGrant#embedUrl(EmbedOptions)} para el mismo proyecto, secreto,
 * vídeo y caducidad.
 */
class MediaVideoServicePlaybackUrlTest extends AbstractIntegrationTest {

    static final String VID = "vid_00000000000000000000000001";
    static final Pattern EMBED = Pattern.compile("^(http://127\\.0\\.0\\.1:\\d+/delivery)/embed/(vid_[^/?]+)\\?t=(prj_[^.]+)\\.(\\d+)\\.([0-9a-f]{64})&progress=5$");
    static final Pattern BASE = Pattern.compile("^(http://127\\.0\\.0\\.1:\\d+/delivery)/p/(prj_[^/]+)/(\\d+)/([0-9a-f]{64})/(vid_[^/]+)$");

    @Autowired Videos videos;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    final FakeVideoService service = FakeVideoService.get();
    TestFixtures.ProvisionedTenant t;
    UUID rootId;

    @BeforeEach
    void seed() {
        service.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        VideoServiceTestSettings.configure(settings, rootId, service.baseUrl());
        t = fixtures.provision("pbk");
    }

    @AfterEach
    void clean() {
        tenantRun(jdbc -> jdbc.update("DELETE FROM media_video WHERE tenant_id = ?", t.tenantId()));
        VideoServiceTestSettings.clear(settings, rootId);
    }

    void tenantRun(java.util.function.Consumer<JdbcTemplate> work) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            work.accept(jdbc);
        });
    }

    UUID insert(String status) {
        UUID id = UUID.randomUUID();
        tenantRun(jdbc -> jdbc.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, declared_size_bytes, size_bytes) "
                + "VALUES (?, ?, 'VIDEO_SERVICE', ?, 'V', ?, 10, 10)", id, t.tenantId(), VID, status));
        return id;
    }

    PlaybackUrl playback(UUID id) { return TenantContext.runAs(t.tenantId(), () -> videos.playbackUrl(id)); }

    @Test
    void embedUrlIsTheSdkEmbedUrlWithProgressAndBaseIsTheSignedPrefix() {
        PlaybackUrl url = playback(insert("READY"));

        assertThat(url.protocol()).isEqualTo(PlaybackUrl.VIDEO_SERVICE);
        Matcher e = EMBED.matcher(url.embedUrl());
        assertThat(e.matches()).as("embedUrl").isTrue();
        Matcher b = BASE.matcher(url.base());
        assertThat(b.matches()).as("base").isTrue();
        long exp = Long.parseLong(e.group(4));
        String delivery = e.group(1);
        assertThat(e.group(2)).isEqualTo(VID);
        assertThat(e.group(3)).isEqualTo(FakeVideoService.PROJECT_ID);
        assertThat(e.group(5)).isEqualTo(PlaybackSigner.sign(FakeVideoService.PLAYBACK_SECRET, VID, exp));
        assertThat(url.expiresAt().getEpochSecond()).isEqualTo(exp);
        assertThat(url.playerOrigin()).isEqualTo(service.baseUrl());   // origen de la entrega, sin ruta

        // mismos bytes que el SDK para el mismo proyecto, secreto, vídeo y caducidad (nowSec = exp - ttl fija la caducidad)
        PlaybackGrant grant = new PlaybackSigner(delivery, FakeVideoService.PROJECT_ID, FakeVideoService.PLAYBACK_SECRET)
                .grant(VID, PlaybackSigner.MIN_TTL_SEC, exp - PlaybackSigner.MIN_TTL_SEC);
        assertThat(grant.exp()).isEqualTo(exp);
        assertThat(url.embedUrl()).isEqualTo(grant.embedUrl(EmbedOptions.builder().progress(5).build()));
        assertThat(url.base()).isEqualTo(grant.base());
        // la renovación y el iframe comparten caducidad y firma
        assertThat(b.group(3)).isEqualTo(String.valueOf(exp));
        assertThat(b.group(4)).isEqualTo(e.group(5));
    }
}
