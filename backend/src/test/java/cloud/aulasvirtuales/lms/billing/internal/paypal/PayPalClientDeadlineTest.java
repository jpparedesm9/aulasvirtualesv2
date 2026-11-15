package cloud.aulasvirtuales.lms.billing.internal.paypal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.mock;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * El tiempo límite de PayPal cubre la llamada entera, no solo hasta las cabeceras: un servidor que responde las cabeceras y deja el
 * cuerpo a medias no puede colgar la hebra (la suite completa se colgó una vez 50 minutos así).
 */
class PayPalClientDeadlineTest {

    private HttpServer server;
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void stallingServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", ex -> {
            ex.sendResponseHeaders(200, 1000);   // promete 1000 bytes...
            try (OutputStream out = ex.getResponseBody()) {
                out.write("{\"access_token\":".getBytes(StandardCharsets.UTF_8));   // ...manda unos pocos y se queda callado
                out.flush();
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (java.io.IOException ignored) {
                // el cliente cortó: es lo esperado
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        release.countDown();
        server.stop(0);
    }

    private PayPalClient client(Duration timeout) {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        BillingProperties props = new BillingProperties("https://api.test", new BillingProperties.PayPal(base, timeout), Duration.ofHours(6), Duration.ofMinutes(5));
        return new PayPalClient(JsonMapper.builder().build(), new PayPalConfigProvider(mock(PlatformSettings.class), props), props);
    }

    @Test
    void aBodyThatNeverFinishesBecomesPayPalErrorWithinTheTimeout() {
        PayPalClient client = client(Duration.ofMillis(800));
        PayPalConfig c = new PayPalConfig("sandbox", "id", "secret", null, null);
        long start = System.nanoTime();
        assertTimeoutPreemptively(Duration.ofSeconds(10), () ->
                assertThatThrownBy(() -> client.token(c)).isInstanceOf(DomainException.class)
                        .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.PAYPAL_ERROR)));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }
}
