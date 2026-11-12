package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Llamadas HTTP al proveedor (descubrimiento, tokens, JWKS) con un plazo total: el {@code timeout} de {@link HttpRequest} de
 * JDK 21 solo cubre hasta las cabeceras, así que un cuerpo que se queda a medias colgaría el hilo (y, con las cachés, todos los
 * ingresos de ese proveedor). Aquí la petición entera —cabeceras y cuerpo, acotado en tamaño— cabe en {@code timeout} o se
 * cancela. Sin seguir redirecciones.
 */
final class OidcHttp {

    /** Tope de lectura de cada respuesta del proveedor. */
    static final int MAX_BODY = 256 * 1024;

    record Response(int status, String body) { }

    private final Duration timeout;
    private final HttpClient http;

    OidcHttp(Duration timeout) {
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    Duration timeout() { return timeout; }

    /** Envía y lee el cuerpo completo dentro del plazo; {@link HttpTimeoutException} si no llega a tiempo, IOException si falla o es demasiado grande. */
    Response send(HttpRequest req) throws IOException {
        CompletableFuture<HttpResponse<byte[]>> future = http.sendAsync(req, info -> new LimitedBody(MAX_BODY));
        try {
            HttpResponse<byte[]> res = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return new Response(res.statusCode(), new String(res.body(), StandardCharsets.UTF_8));
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new HttpTimeoutException("provider did not answer within " + timeout.toMillis() + " ms");
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) throw io;
            throw new IOException(cause == null ? "request failed" : cause.getClass().getSimpleName(), cause);
        }
    }

    /** Junta el cuerpo en memoria y corta la descarga en cuanto pasa de {@code limit} bytes. */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private Flow.Subscription subscription;

        LimitedBody(int limit) { this.limit = limit; }

        @Override
        public CompletionStage<byte[]> getBody() { return result; }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            subscription = s;
            s.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (result.isDone()) return;
            for (ByteBuffer b : items) {
                if (out.size() + b.remaining() > limit) {
                    subscription.cancel();
                    result.completeExceptionally(new IOException("response too large"));
                    return;
                }
                byte[] chunk = new byte[b.remaining()];
                b.get(chunk);
                out.write(chunk, 0, chunk.length);
            }
        }

        @Override
        public void onError(Throwable t) { result.completeExceptionally(t); }

        @Override
        public void onComplete() { result.complete(out.toByteArray()); }
    }
}
