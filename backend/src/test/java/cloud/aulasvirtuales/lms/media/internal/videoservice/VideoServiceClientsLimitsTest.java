package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.support.FakeVideoService;
import com.kiwikoders.video.VideoServiceClient;
import com.kiwikoders.video.VideoServiceException;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** Tope de 256 KB y plazo total de las respuestas JSON del servicio de vídeo (SDK 0.3.0), y validación de {@code request-timeout}. */
class VideoServiceClientsLimitsTest {

    static final int CAP = 256 * 1024;
    static final String PATH = "/v1/allowed-origins";

    final FakeVideoService fake = FakeVideoService.get();
    VideoServiceClients clients;

    @BeforeEach
    void start() {
        fake.reset();
        VideoServiceProperties props = new VideoServiceProperties("https://api.example.test", Duration.ofSeconds(2), Duration.ofSeconds(5),
                Duration.ofHours(2), null, null, null);
        clients = new VideoServiceClients(props);
    }

    @AfterEach
    void stop() {
        fake.reset();
        clients.close();
    }

    VideoServiceConfig config() {
        return new VideoServiceConfig(fake.baseUrl(), fake.baseUrl() + "/delivery", FakeVideoService.PROJECT_ID, FakeVideoService.API_KEY,
                FakeVideoService.PLAYBACK_SECRET, FakeVideoService.WEBHOOK_SECRET, "", "", "");
    }

    @Test
    void aResponseOverTheCapIsRejectedWithoutLeakingTheBody() {
        fake.respondOversizedJson("GET", PATH, CAP + 1024);

        assertThatThrownBy(() -> clients.call(config(), VideoServiceClient::getAllowedOrigins))
                .isInstanceOfSatisfying(VideoServiceException.class, e -> {
                    assertThat(e.status()).isZero();
                    assertThat(e.code()).isEqualTo("RESPONSE_TOO_LARGE");
                    assertThat(e.getMessage()).doesNotContain("SECRETBODY").doesNotContain(fake.baseUrl()).doesNotContain(FakeVideoService.API_KEY);
                    assertThat(VideoServiceClients.safeDescription(e)).isEqualTo("VideoServiceException 0 RESPONSE_TOO_LARGE");
                    assertThat(e.isTransient()).isFalse();
                });
    }

    @Test
    void aResponseJustUnderTheCapStillParses() {
        fake.respondOversizedJson("GET", PATH, CAP - 64);

        var origins = clients.call(config(), VideoServiceClient::getAllowedOrigins);

        assertThat(origins.origins()).hasSize(1);
        assertThat(origins.origins().get(0).length()).isGreaterThan(CAP - 200);
    }

    /** Un origen de entrega que el SDK no admite como de confianza (no http/https) se ignora: no convierte cada llamada en CONFIG_INVALID. */
    @Test
    void anUnusableDeliveryOriginIsSkippedInsteadOfBreakingEveryCall() {
        for (String delivery : new String[] {"ftp://cdn.example.test/delivery", "file:///delivery", "cdn.example.test"}) {
            VideoServiceConfig c = new VideoServiceConfig(fake.baseUrl(), delivery, FakeVideoService.PROJECT_ID, FakeVideoService.API_KEY,
                    FakeVideoService.PLAYBACK_SECRET, FakeVideoService.WEBHOOK_SECRET, "", "", "");

            assertThat(clients.forConfig(c)).as(delivery).isNotNull();
            assertThat(clients.call(c, VideoServiceClient::getAllowedOrigins)).as(delivery).isNotNull();
        }
    }

    @Test
    void tooLargeIsDefinitiveForIngestAndHasAFixedTextInTheConnectionTester() {
        VideoServiceException e = new VideoServiceException(0, "RESPONSE_TOO_LARGE", "mensaje del SDK con host");

        assertThat(e.isTransient()).isFalse();
        assertThat(VideoServiceConnectionTester.describe(e)).isEqualTo("El servicio de vídeo devolvió una respuesta demasiado grande")
                .doesNotContain("host");
    }

    @Test
    void requestTimeoutMustBePositiveAndNamesTheProperty() {
        for (String bad : new String[] {"0s", "-5s"}) {
            assertThatThrownBy(() -> bind(Map.of("app.media.videoservice.request-timeout", bad)))
                    .isInstanceOf(BindException.class)
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .rootCause().hasMessageContaining("app.media.videoservice.request-timeout");
        }
        assertThat(bind(Map.of()).requestTimeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(bind(Map.of("app.media.videoservice.request-timeout", "3s")).requestTimeout()).isEqualTo(Duration.ofSeconds(3));
        assertThatThrownBy(() -> new VideoServiceProperties(null, null, Duration.ZERO, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("app.media.videoservice.request-timeout");
    }

    @Test
    void downloadTimeoutMustBePositiveAndNamesTheProperty() {
        String key = "app.media.videoservice.knowledge.download-timeout";
        for (String bad : new String[] {"0s", "-5s"}) {
            assertThatThrownBy(() -> bind(Map.of(key, bad)))
                    .isInstanceOf(BindException.class)
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .rootCause().hasMessageContaining(key);
        }
        assertThat(bind(Map.of()).knowledge().downloadTimeout()).isEqualTo(Duration.ofSeconds(60));
        assertThat(bind(Map.of(key, "7s")).knowledge().downloadTimeout()).isEqualTo(Duration.ofSeconds(7));
        assertThat(new VideoServiceProperties.Knowledge(0, 0, 0, null).downloadTimeout()).isEqualTo(Duration.ofSeconds(60));
        assertThatThrownBy(() -> new VideoServiceProperties.Knowledge(0, 0, 0, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(key);
    }

    static VideoServiceProperties bind(Map<String, Object> src) {
        return new Binder(new MapConfigurationPropertySource(src)).bindOrCreate("app.media.videoservice", VideoServiceProperties.class);
    }
}
