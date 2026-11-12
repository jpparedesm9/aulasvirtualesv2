package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.ImportRequest;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.internal.domain.Asset;
import cloud.aulasvirtuales.lms.storage.internal.repo.AssetRepository;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Year;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Importa a un asset {@code READY} un objeto que ya existe fuera de {@code Assets}. Todo el trabajo con el almacenamiento va FUERA de
 * transacción; la única transacción es el insert, que va el último: un fallo nunca deja una fila sin objeto (y si el insert falla, el
 * objeto recién escrito se borra).
 */
class AssetImporter {

    private static final Logger log = LoggerFactory.getLogger(AssetImporter.class);

    static final long MAX_URL_BYTES = 5L * 1024 * 1024 * 1024;
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
    static final Duration TOTAL_TIMEOUT = Duration.ofMinutes(30);
    /** Un solo hilo demonio compartido: solo cierra flujos al vencer el plazo, nunca hace trabajo propio. */
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread t = new Thread(runnable, "asset-import-watchdog");
        t.setDaemon(true);
        return t;
    });
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]");

    private final AssetRepository assets;
    private final ObjectStorage storage;
    private final TransactionTemplate tx;
    private final long maxUrlBytes;
    private final Duration totalTimeout;
    private final boolean allowLoopbackHttp;
    private final HttpClient http;

    AssetImporter(AssetRepository assets, ObjectStorage storage, TransactionTemplate tx) {
        this(assets, storage, tx, MAX_URL_BYTES, CONNECT_TIMEOUT, TOTAL_TIMEOUT, false);
    }

    /** {@code allowLoopbackHttp} solo lo activan las pruebas (servidor local): en producción el esquema https es obligatorio. */
    AssetImporter(AssetRepository assets, ObjectStorage storage, TransactionTemplate tx, long maxUrlBytes, Duration connectTimeout,
                  Duration totalTimeout, boolean allowLoopbackHttp) {
        this.assets = assets;
        this.storage = storage;
        this.tx = tx;
        this.maxUrlBytes = maxUrlBytes;
        this.totalTimeout = totalTimeout;
        this.allowLoopbackHttp = allowLoopbackHttp;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(connectTimeout).build();
    }

    Asset fromBucket(String sourceBucket, String sourceKey, String accessKey, String secretKey, ImportRequest r) {
        validate(r);
        try (ObjectStorage.Source src = storage.openSource(sourceBucket, accessKey, secretKey)) {
            ObjectStorage.ObjectMeta source = src.head(sourceKey).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            UUID id = UUID.randomUUID();
            String key = canonicalKey(id, r);
            try {
                boolean copied = false;
                if (src.canServerSideCopy()) {
                    try {
                        storage.copyObject(sourceBucket, sourceKey, key, r.contentType());
                        copied = true;
                    } catch (ObjectStorage.CopyUnsupportedException e) {
                        log.info("El almacenamiento no copia entre buckets; se pasa el objeto por streaming");
                    }
                }
                if (!copied) {
                    try (InputStream in = src.get(sourceKey)) {
                        storage.putStream(key, r.contentType(), in, source.sizeBytes());
                    } catch (IOException io) {
                        throw new java.io.UncheckedIOException(io);
                    }
                }
            } catch (RuntimeException e) {
                deleteDestinationQuietly(key);
                throw e;
            }
            Asset asset = register(id, key, r, source.sizeBytes());
            try {
                src.delete(sourceKey);
            } catch (RuntimeException e) {
                log.warn("No se pudo borrar el objeto de origen {}/{} tras importarlo: {}", sourceBucket, sourceKey, e.toString());
            }
            return asset;
        }
    }

    Asset fromUrl(URI url, ImportRequest r) {
        validate(r);
        requireAllowedUrl(url);
        UUID id = UUID.randomUUID();
        String key = canonicalKey(id, r);
        long expected = -1;
        long deadline = System.nanoTime() + totalTimeout.toNanos();
        try {
            // El timeout de la petición solo acota la espera de las cabeceras; el cuerpo lo acota el vigilante de más abajo.
            HttpRequest request = HttpRequest.newBuilder(url).GET().timeout(totalTimeout).build();
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) throw new DomainException(ErrorCode.ASSET_INVALID, "download-status");
                expected = response.headers().firstValueAsLong("Content-Length").orElse(-1);
                if (expected > maxUrlBytes) throw new DomainException(ErrorCode.ASSET_INVALID, "size > " + maxUrlBytes);
                CappedInputStream capped = new CappedInputStream(body, maxUrlBytes, deadline);
                // Plazo total de pared: un servidor que manda las cabeceras y se queda mudo bloquearía read() para siempre.
                // Al vencer, el vigilante cierra el cuerpo (despierta la lectura) y marca el flujo como caducado.
                ScheduledFuture<?> watchdog = WATCHDOG.schedule(() -> {
                    capped.expire();
                    closeQuietly(body);
                }, Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                try {
                    storage.putStream(key, r.contentType(), capped, expected);
                } finally {
                    watchdog.cancel(false);
                }
                if (capped.expired()) throw new CapExceeded("time cap");   // el cierre pudo verse como fin de flujo: no es una copia completa
            }
        } catch (DomainException e) {
            deleteDestinationQuietly(key);
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            deleteDestinationQuietly(key);
            throw new DomainException(ErrorCode.ASSET_INVALID, "download-interrupted");
        } catch (IOException | RuntimeException e) {
            deleteDestinationQuietly(key);
            if (hasCause(e, CapExceeded.class)) throw new DomainException(ErrorCode.ASSET_INVALID, "import-limit");
            log.warn("Falló la descarga de una importación (causas: {})", causeChain(e));
            throw new DomainException(ErrorCode.ASSET_INVALID, "download-failed");
        }
        return register(id, key, r, expected);
    }

    /** Bytes que genera el servidor: mismas reglas que una importación, más el tope {@code maxBytes} y que el contenido sea del tipo declarado. */
    Asset fromBytes(byte[] content, ImportRequest r, long maxBytes) {
        validate(r);
        if (content == null || content.length == 0 || content.length > maxBytes) throw new DomainException(ErrorCode.ASSET_INVALID, "size");
        if (!AssetTypePolicy.contentMatches(r.contentType(), content)) throw new DomainException(ErrorCode.ASSET_INVALID, "content");
        UUID id = UUID.randomUUID();
        String key = canonicalKey(id, r);
        try {
            storage.putStream(key, r.contentType(), new java.io.ByteArrayInputStream(content), content.length);
        } catch (RuntimeException e) {
            deleteDestinationQuietly(key);
            throw e;
        }
        return register(id, key, r, content.length);
    }

    /** HEAD del destino (tamaño y etag reales) y, solo entonces, la fila {@code READY}. */
    private Asset register(UUID id, String key, ImportRequest r, long expectedSize) {
        try {
            ObjectStorage.ObjectMeta stored = storage.head(key).orElseThrow(() -> new DomainException(ErrorCode.ASSET_INVALID, "object missing"));
            if (expectedSize >= 0 && stored.sizeBytes() != expectedSize) throw new DomainException(ErrorCode.ASSET_INVALID, "size mismatch");
            Asset asset = new Asset(id, key, r.contentType(), stored.sizeBytes(), safeName(r.filename()),
                    Asset.Visibility.valueOf(r.visibility().name()), r.ownerUserId(), r.purpose());
            asset.markReady(stored.sizeBytes(), stored.etag());
            tx.executeWithoutResult(status -> assets.saveAndFlush(asset));
            return asset;
        } catch (RuntimeException e) {
            deleteDestinationQuietly(key);
            throw e;
        }
    }

    private void validate(ImportRequest r) {
        if (r == null || isBlank(r.filename()) || isBlank(r.contentType()) || r.purpose() == null || r.visibility() == null) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
        // Mismas reglas que requestUpload: el tipo debe ser el del propósito y lo que no es de marca/portada es siempre privado.
        if (!AssetTypePolicy.allows(r.purpose(), r.contentType())) throw new DomainException(ErrorCode.ASSET_INVALID, r.contentType());
        boolean mayBePublic = r.purpose() == cloud.aulasvirtuales.lms.storage.AssetPurpose.BRANDING
                || r.purpose() == cloud.aulasvirtuales.lms.storage.AssetPurpose.SITE_IMAGE
                || r.purpose() == cloud.aulasvirtuales.lms.storage.AssetPurpose.EVENT_COVER;
        if (!mayBePublic && r.visibility() != UploadRequest.Visibility.PRIVATE) throw new DomainException(ErrorCode.ASSET_INVALID, "visibility");
    }

    private void requireAllowedUrl(URI url) {
        String scheme = url == null ? null : url.getScheme();
        String host = url == null ? null : url.getHost();
        if (host == null) throw new DomainException(ErrorCode.VALIDATION);
        boolean https = "https".equalsIgnoreCase(scheme);
        boolean localHttp = allowLoopbackHttp && "http".equalsIgnoreCase(scheme) && LOOPBACK_HOSTS.contains(host.toLowerCase(java.util.Locale.ROOT));
        if (!https && !localHttp) throw new DomainException(ErrorCode.VALIDATION);
    }

    static String canonicalKey(UUID id, ImportRequest r) {
        String scope = r.visibility() == UploadRequest.Visibility.PUBLIC ? "pub" : "prv";
        return "t/" + TenantContext.require() + "/" + scope + "/" + Year.now() + "/" + id;
    }

    static String safeName(String filename) { return filename.replaceAll("[^A-Za-z0-9._-]", "_"); }

    private void deleteDestinationQuietly(String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException e) {
            log.warn("No se pudo limpiar el objeto {} de una importación fallida: {}", key, e.toString());
        }
    }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }

    /** Solo nombres de clase: los mensajes de las excepciones de red pueden llevar la URL. */
    private static String causeChain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        for (Throwable c = t; c != null && depth < 6; c = c.getCause(), depth++) {
            if (depth > 0) sb.append(" <- ");
            sb.append(c.getClass().getName());
        }
        return sb.toString();
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException | RuntimeException ignored) {
            // ya cerrado o roto: da igual, la lectura fallará o se marcó como caducada
        }
    }

    private static boolean hasCause(Throwable t, Class<? extends Throwable> type) {
        for (Throwable c = t; c != null; c = c.getCause()) if (type.isInstance(c)) return true;
        return false;
    }

    /** Se pasó del tope de bytes o del tiempo total: aborta la lectura (y con ella la subida). */
    static final class CapExceeded extends IOException {
        CapExceeded(String message) { super(message); }
    }

    /** Cuenta los bytes y corta al pasar del tope o del plazo total (la cabecera Content-Length puede faltar o mentir). */
    static final class CappedInputStream extends FilterInputStream {
        private final long max;
        private final long deadlineNanos;
        private long read;
        private volatile boolean expired;

        CappedInputStream(InputStream in, long max, long deadlineNanos) {
            super(in);
            this.max = max;
            this.deadlineNanos = deadlineNanos;
        }

        /** El vigilante venció el plazo total: cualquier lectura posterior (o en curso) falla en vez de parecer un fin de flujo. */
        void expire() { expired = true; }
        boolean expired() { return expired; }

        @Override public int read() throws IOException {
            int b = super.read();
            if (expired) throw new CapExceeded("time cap");
            if (b >= 0) count(1);
            return b;
        }

        @Override public int read(byte[] buf, int off, int len) throws IOException {
            int n = super.read(buf, off, len);
            if (expired) throw new CapExceeded("time cap");
            if (n > 0) count(n);
            return n;
        }

        private void count(int n) throws IOException {
            read += n;
            if (read > max) throw new CapExceeded("size cap");
            if (System.nanoTime() - deadlineNanos > 0) throw new CapExceeded("time cap");
        }
    }
}
