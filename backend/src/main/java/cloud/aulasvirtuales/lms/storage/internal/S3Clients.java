package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Class: S3Clients
 *
 * Rebuildable S3 clients: they are recreated when the effective configuration (database over environment) changes. The
 * previous client is closed after a grace period so that operations in flight are not cut off.
 */
@Component
public class S3Clients implements DisposableBean {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(S3Clients.class);

    public record Holder(StorageProperties props, S3Client s3, S3Presigner presigner) implements AutoCloseable {
        @Override
        public void close() {
            s3.close();
            presigner.close();
        }
    }

    private final StorageConfigProvider config;
    private final ScheduledExecutorService closer;
    private final Duration grace;
    private final AtomicReference<Holder> current = new AtomicReference<>();

    @Autowired
    public S3Clients(StorageConfigProvider config) {
        this(config, Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "s3-clients-closer");
            t.setDaemon(true);
            return t;
        }), Duration.ofSeconds(60));
    }

    S3Clients(StorageConfigProvider config, ScheduledExecutorService closer, Duration grace) {
        this.config = config;
        this.closer = closer;
        this.grace = grace;
    }

    public Holder holder() {
        StorageProperties now = config.current();
        Holder h = current.get();
        if (h != null && h.props().equals(now)) return h;
        synchronized (this) {
            h = current.get();
            if (h != null && h.props().equals(now)) return h;
            Holder fresh;
            try {
                fresh = build(now);
            } catch (RuntimeException e) {
                log.warn("Configuración de almacenamiento inválida o incompleta; no se pudo construir el cliente S3 ({})", e.getClass().getSimpleName());
                throw new DomainException(ErrorCode.STORAGE_NOT_CONFIGURED);
            }
            current.set(fresh);
            if (h != null) {
                Holder old = h;
                closer.schedule(old::close, grace.toMillis(), TimeUnit.MILLISECONDS);
            }
            return fresh;
        }
    }

    /**
     * Function: requireConfigured
     *
     * The current clients, only when storage is configured (an explicit endpoint).
     *
     * Throws:
     *
     *    DomainException - {@code STORAGE_NOT_CONFIGURED} when there is no endpoint or the clients cannot be built.
     */
    public Holder requireConfigured() {
        if (!config.current().isConfigured()) throw new DomainException(ErrorCode.STORAGE_NOT_CONFIGURED);
        Holder h = holder();
        if (!h.props().isConfigured()) throw new DomainException(ErrorCode.STORAGE_NOT_CONFIGURED);
        return h;
    }

    /**
     * Function: build
     *
     * Builds a client and a presigner for the given configuration, always against its explicit endpoint.
     *
     * Throws:
     *
     *    IllegalArgumentException - When the endpoint is blank: without it the SDK would sign requests for its default
     *                               AWS endpoint, a provider nobody configured.
     */
    public static Holder build(StorageProperties p) {
        if (!p.isConfigured()) throw new IllegalArgumentException("S3 endpoint is required");
        S3Configuration cfg = S3Configuration.builder().pathStyleAccessEnabled(p.pathStyle()).build();
        AwsCredentialsProvider creds = p.accessKey() == null || p.accessKey().isBlank()
                ? DefaultCredentialsProvider.create()
                : StaticCredentialsProvider.create(AwsBasicCredentials.create(p.accessKey(), p.secretKey()));
        Region region = Region.of(p.region() == null || p.region().isBlank() ? "us-east-1" : p.region());
        URI endpoint = URI.create(p.endpoint());
        // checksums only when required: interoperability with R2, MinIO, OVHcloud and other S3-compatible stores
        var s3 = S3Client.builder().region(region).credentialsProvider(creds).serviceConfiguration(cfg)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED).endpointOverride(endpoint);
        var presigner = S3Presigner.builder().region(region).credentialsProvider(creds).serviceConfiguration(cfg)
                .endpointOverride(endpoint);
        return new Holder(p, s3.build(), presigner.build());
    }

    @Override
    public void destroy() {
        Holder h = current.getAndSet(null);
        if (h != null) h.close();
        closer.shutdownNow();
    }
}
