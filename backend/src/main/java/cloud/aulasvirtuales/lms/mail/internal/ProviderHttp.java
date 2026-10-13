package cloud.aulasvirtuales.lms.mail.internal;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Cliente HTTP+JSON común a los proveedores de correo: sin redirecciones, plazo total (cabeceras + cuerpo) y tope de tamaño de
 * respuesta. Los fallos de red, de tiempo o de preparación se convierten en {@link MailException} con estado 0 y un texto que
 * nombra al proveedor; el estado HTTP lo interpreta cada proveedor. {@link HttpClient} negocia HTTP/2 cuando el servidor lo
 * admite: los envíos en paralelo comparten una conexión multiplexada.
 */
final class ProviderHttp implements AutoCloseable {

    private static final int MAX_BODY = 64 * 1024;

    /** Respuesta ya leída: un cuerpo vacío o que no es JSON vale como objeto vacío; {@code retryAfter} es null si no venía. */
    record Response(int status, JsonNode json, Duration retryAfter) {
        boolean ok() { return status >= 200 && status < 300; }
    }

    private final String name;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final ExecutorService reader = Executors.newVirtualThreadPerTaskExecutor();

    ProviderHttp(String name, Duration connectTimeout, ObjectMapper mapper) {
        this.name = name;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(connectTimeout).build();
    }

    /** Ejecuta la petición ({@code body} null = sin cuerpo) dentro de {@code timeout} y devuelve la respuesta, sea cual sea su HTTP. */
    Response exchange(HttpRequest.Builder b, String method, Object body, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        CompletableFuture<HttpResponse<InputStream>> pending = null;
        InputStream in = null;
        try {
            b.timeout(timeout).header("Accept", "application/json");
            if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
            else b.header("Content-Type", "application/json; charset=utf-8").method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
            pending = http.sendAsync(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            // HttpRequest.timeout solo cubre hasta las cabeceras: el plazo total (cabeceras + cuerpo) se impone aquí
            HttpResponse<InputStream> r = pending.get(remaining(deadline), TimeUnit.NANOSECONDS);
            in = r.body();
            InputStream stream = in;
            byte[] bytes = reader.submit(() -> stream.readNBytes(MAX_BODY + 1)).get(remaining(deadline), TimeUnit.NANOSECONDS);
            if (bytes.length > MAX_BODY) throw new MailException(0, "Respuesta de " + name + " demasiado grande");
            return new Response(r.statusCode(), parse(bytes), retryAfter(r.headers().firstValue("Retry-After").orElse(null)));
        } catch (TimeoutException e) {
            throw new MailException(0, "Tiempo de espera agotado con " + name);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) throw new MailException(0, "Tiempo de espera agotado con " + name);
            throw new MailException(0, "Sin conexión con " + name + " (" + cause.getClass().getSimpleName() + ")", cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MailException(0, "Petición a " + name + " interrumpida");
        } catch (JacksonException e) {
            throw new MailException(0, "No se pudo preparar la petición a " + name, e);
        } finally {
            if (pending != null) pending.cancel(true);
            if (in != null) {
                try { in.close(); } catch (IOException ignored) { /* ya se descarta la conexión */ }
            }
        }
    }

    /** {@code Retry-After} en segundos (la forma de fecha HTTP no se usa en estas API); ausente o ilegible = null. */
    static Duration retryAfter(String header) {
        if (header == null) return null;
        try {
            long s = Long.parseLong(header.trim());
            return s < 0 ? null : Duration.ofSeconds(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private JsonNode parse(byte[] bytes) {
        try {
            return bytes.length == 0 ? mapper.createObjectNode() : mapper.readTree(bytes);
        } catch (JacksonException e) {
            return mapper.createObjectNode();
        }
    }

    private static long remaining(long deadline) { return Math.max(1, deadline - System.nanoTime()); }

    @Override
    public void close() {
        reader.shutdownNow();
        http.close();
    }
}
