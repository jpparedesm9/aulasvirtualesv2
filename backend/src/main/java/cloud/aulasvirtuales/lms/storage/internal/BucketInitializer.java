package cloud.aulasvirtuales.lms.storage.internal;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetBucketPolicyRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Class: BucketInitializer
 * Creates the bucket if it does not exist and makes sure the anonymous-read policy exists for the public objects only
 * ({@code t/<tenant>/pub/...}); private ones ({@code prv}) are served only through presigned URLs. It never fails startup.
 *
 * If the first attempt fails (for example on the first deployment Caddy is still obtaining certificates and
 * {@code https://s3.<domain>} does not answer), it retries in the background with growing waits (10 s, 30 s, 60 s and
 * then every 5 min, at most {@value #MAX_RETRIES} retries) until the bucket exists and the policy step has run. While storage
 * is not configured it waits for the portal, checking every minute.
 *
 * The background retry runs on its own executor, so {@code app.scheduling.enabled} does not stop it;
 * {@code app.storage.bucket-init.retry=false} does (the test profile sets it, so no test context keeps a thread that could
 * sign a request with whatever settings another test committed). The startup attempt always runs.
 */
@Component
public class BucketInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BucketInitializer.class);
    static final int MAX_RETRIES = 24;
    private static final long[] BACKOFF_SECONDS = {10, 30, 60};
    private static final long STEADY_SECONDS = 300;

    private final S3Clients clients;
    private final StorageConfigProvider config;
    private final ScheduledExecutorService retries;
    private final boolean retry;
    private final AtomicBoolean done = new AtomicBoolean();

    @Autowired
    public BucketInitializer(S3Clients clients, StorageConfigProvider config,
                             @Value("${app.storage.bucket-init.retry:true}") boolean retry) {
        this(clients, config, Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "bucket-initializer");
            t.setDaemon(true);
            return t;
        }), retry);
    }

    BucketInitializer(S3Clients clients, StorageConfigProvider config, ScheduledExecutorService retries) {
        this(clients, config, retries, true);
    }

    BucketInitializer(S3Clients clients, StorageConfigProvider config, ScheduledExecutorService retries, boolean retry) {
        this.clients = clients;
        this.config = config;
        this.retries = retries;
        this.retry = retry;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!attempt() && retry) scheduleRetry(1);
    }

    @PreDestroy
    void shutdown() { retries.shutdownNow(); }

    static long delaySeconds(int retry) {
        return retry <= BACKOFF_SECONDS.length ? BACKOFF_SECONDS[retry - 1] : STEADY_SECONDS;
    }

    /** Returns true when the bucket exists and the policy step finished (nothing is left to retry). */
    private boolean attempt() {
        if (!config.current().isConfigured()) {
            log.info("Almacenamiento sin configurar: se reintentará cuando el portal lo configure");
            return false;
        }
        try {
            boolean ok = ensureBucket() && ensurePublicReadPolicy();
            if (ok) done.set(true);
            return ok;
        } catch (Exception e) {
            log.error("No se pudo preparar el bucket {}: {}", config.current().bucket(), e.toString());
            return false;
        }
    }

    private void scheduleRetry(int retry) {
        boolean waitingForConfig = !config.current().isConfigured();
        if (!waitingForConfig && retry > MAX_RETRIES) {
            log.error("Bucket {}: se agotaron los {} reintentos; configura el bucket y su política a mano (docs/deploy.md)",
                    config.current().bucket(), MAX_RETRIES);
            return;
        }
        long delay = waitingForConfig ? 60 : delaySeconds(retry);
        try {
            retries.schedule(() -> {
                if (done.get()) return;
                if (attempt()) {
                    log.info("Bucket {} preparado tras {} reintento(s)", config.current().bucket(), retry);
                } else {
                    scheduleRetry(waitingForConfig ? 1 : retry + 1);
                }
            }, delay, TimeUnit.SECONDS);
        } catch (RuntimeException e) {
            log.warn("No se pudo programar el reintento del bucket {}: {}", config.current().bucket(), e.toString());
        }
    }

    private boolean ensureBucket() {
        try {
            clients.holder().s3().headBucket(HeadBucketRequest.builder().bucket(config.current().bucket()).build());
            return true;
        } catch (NoSuchBucketException e) {
            log.warn("Bucket {} no existe: creándolo (entorno de desarrollo/pruebas)", config.current().bucket());
            try {
                clients.holder().s3().createBucket(CreateBucketRequest.builder().bucket(config.current().bucket()).build());
                return true;
            } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException ignored) {
                log.info("Bucket {} ya existe (creado en paralelo)", config.current().bucket());
                return true;
            } catch (Exception ex) {
                log.error("No se pudo crear el bucket {}: {}", config.current().bucket(), ex.toString());
                return false;
            }
        } catch (Exception e) {
            log.error("No se pudo comprobar el bucket {}: {}", config.current().bucket(), e.toString());
            return false;
        }
    }

    /*
     * Function: ensurePublicReadPolicy
     * Writes the anonymous-read policy for t/<tenant>/pub/* unless the bucket already has one.
     *
     * Outcomes, decided by exception type and status only:
     *   - 404 on GetBucketPolicy means "no policy yet": the policy is written.
     *   - A transient S3Exception (429, 500, 502, 503, 504) on read or on write, or any exception that is not an
     *     S3Exception (network failures, SdkClientException): the attempt is not done and is retried.
     *   - Any other S3Exception is a rejection by the provider (it has no bucket policies or does not let this key
     *     manage them): the step ends without retry, since public files are served through the configured public domain.
     *
     * Returns:
     *   true when there is nothing left to retry, false when the attempt must be repeated.
     */
    private boolean ensurePublicReadPolicy() {
        try {
            clients.holder().s3().getBucketPolicy(GetBucketPolicyRequest.builder().bucket(config.current().bucket()).build());
            return true;   // a policy already exists: it is not overwritten
        } catch (S3Exception e) {
            if (transientStatus(e.statusCode())) return policyAttemptFailed("leer", e);
            if (e.statusCode() != 404) return providerWithoutPolicies();
        } catch (Exception e) {
            log.warn("No se pudo leer la política del bucket {}: {}", config.current().bucket(), e.toString());
            return false;
        }
        String policy = """
            {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},
             "Action":["s3:GetObject"],"Resource":["arn:aws:s3:::%s/t/*/pub/*"]}]}
            """.formatted(config.current().bucket());
        try {
            clients.holder().s3().putBucketPolicy(PutBucketPolicyRequest.builder().bucket(config.current().bucket()).policy(policy).build());
            return true;
        } catch (S3Exception e) {
            if (transientStatus(e.statusCode())) return policyAttemptFailed("aplicar", e);
            return providerWithoutPolicies();
        } catch (Exception e) {
            log.warn("No se pudo aplicar la política de lectura pública a {} ({}). Los assets PUBLIC no serán accesibles hasta que se "
                    + "configure manualmente la lectura anónima de t/*/pub/* (o se sirvan por CDN/proxy).", config.current().bucket(), e.toString());
            return false;
        }
    }

    /** Returns true for statuses that mean "try again later" rather than "this provider rejects the call". */
    private static boolean transientStatus(int status) {
        return status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
    }

    private boolean policyAttemptFailed(String action, S3Exception e) {
        log.warn("No se pudo {} la política del bucket {}: {}", action, config.current().bucket(), e.toString());
        return false;
    }

    /** Ends the policy step with a single INFO line; it never logs the exception, credentials or the policy body. */
    private boolean providerWithoutPolicies() {
        log.info("El proveedor rechazó las políticas de bucket: los archivos públicos se sirven por el dominio público configurado");
        return true;
    }
}
