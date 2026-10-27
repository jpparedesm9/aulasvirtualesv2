package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Storage;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import com.kiwikoders.video.VideoServiceClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * AV es dueña de la lista de orígenes permitidos del proyecto (spec §3.8): {@code https://*.<base>} (el dominio base desnudo es de plataforma
 * y no reproduce vídeo, así que no se lista aparte) más {@code https://<host>} de cada dominio propio verificado de una institución activa.
 * Cuando la lista cambia y hay S3 configurado, reescribe también la regla CORS del bucket con esos dominios. Lo llaman el planificador
 * ({@code MediaScheduler}), «Sincronizar orígenes ahora» y el guardado de los ajustes. HTTP bloqueante: nunca dentro de una transacción.
 */
@Component
public class VideoServiceOriginsSync implements OriginsSync {

    private static final Logger log = LoggerFactory.getLogger(VideoServiceOriginsSync.class);

    private final VideoServiceConfigProvider config;
    private final VideoServiceClients clients;
    private final TenantLookup tenants;
    private final TenancyProperties tenancy;
    private final Storage storage;
    private final PlatformSettings settings;
    private final AtomicReference<LastSync> last = new AtomicReference<>();
    /** Total deseado de la última auditoría de desbordamiento: no se repite cada 10 min mientras nada cambie. */
    private final AtomicInteger lastOverflowTotal = new AtomicInteger(-1);
    /**
     * Dominios propios (sin tope) de la última regla CORS escrita en este proceso; {@code null} = ninguna aún. Con más de 50 dominios un dominio
     * nuevo no cambia la lista del servicio (truncada) pero sí debe entrar en el bucket (hasta 100), así que se compara aparte.
     */
    private final AtomicReference<List<String>> lastCorsCustom = new AtomicReference<>();

    public VideoServiceOriginsSync(VideoServiceConfigProvider config, VideoServiceClients clients, TenantLookup tenants,
                                   TenancyProperties tenancy, Storage storage, PlatformSettings settings) {
        this.config = config;
        this.clients = clients;
        this.tenants = tenants;
        this.tenancy = tenancy;
        this.storage = storage;
        this.settings = settings;
    }

    @Override
    public List<String> desired() {
        List<String> all = wanted(customOrigins());
        return all.subList(0, Math.min(all.size(), AllowedOrigins.DEFAULT_MAX));
    }

    @Override
    public int desiredTotal() {
        return wanted(customOrigins()).size();
    }

    @Override
    public Optional<LastSync> lastSync() {
        return Optional.ofNullable(last.get());
    }

    @Override
    public String corsRuleJson() {
        return storage.bucketCorsRuleJson(customOrigins());
    }

    /** Una sola consulta de los dominios propios para las tres cosas (la consola las pide juntas en cada GET). */
    @Override
    public Preview preview() {
        List<String> custom = customOrigins();
        List<String> all = wanted(custom);
        return new Preview(all.subList(0, Math.min(all.size(), AllowedOrigins.DEFAULT_MAX)), all.size(), storage.bucketCorsRuleJson(custom));
    }

    @Override
    public SyncResult sync() {
        VideoServiceConfig cfg = config.require();
        try {
            List<String> custom = customOrigins();
            List<String> all = wanted(custom);
            VideoServiceClient client = clients.forConfig(cfg);
            AllowedOrigins current = AllowedOrigins.of(client.getAllowedOrigins());
            int max = current.max();
            List<String> send = List.copyOf(all.subList(0, Math.min(all.size(), max)));
            boolean overflow = all.size() > max;
            boolean changed = !ordered(current.origins()).equals(send);
            if (changed) client.setAllowedOrigins(send);                  // PUT sustituye la lista completa
            String cors = changed || !custom.equals(lastCorsCustom.get()) ? rewriteBucketCors(custom) : "skipped";
            List<String> now = changed ? send : current.origins();
            last.set(new LastSync(now.size(), max, overflow, false, Instant.now()));
            audit(changed, overflow, now.size(), all.size(), max, cors);
            return new SyncResult(now, max, changed, overflow);
        } catch (RuntimeException e) {
            LastSync prev = last.get();
            last.set(prev == null ? new LastSync(0, AllowedOrigins.DEFAULT_MAX, false, true, Instant.now())
                    : new LastSync(prev.count(), prev.max(), prev.overflow(), true, Instant.now()));
            throw e;
        }
    }

    private List<String> customOrigins() {
        return tenants.verifiedCustomHostnames().stream().map(h -> "https://" + h.toLowerCase(Locale.ROOT)).distinct().sorted().toList();
    }

    /** Lista deseada completa (sin tope): comodín primero, luego los dominios propios en orden alfabético. */
    private List<String> wanted(List<String> custom) {
        List<String> out = new ArrayList<>(custom.size() + 1);
        out.add(wildcard());
        custom.stream().filter(o -> !o.equals(wildcard())).forEach(out::add);
        return out;
    }

    private String wildcard() {
        return "https://*." + tenancy.baseDomain();
    }

    /** Normaliza la lista del servicio con el mismo criterio que la deseada: la misma lista en otro orden no provoca un PUT. */
    private List<String> ordered(List<String> origins) {
        String w = wildcard();
        List<String> norm = origins.stream().map(o -> o == null ? "" : o.trim().toLowerCase(Locale.ROOT)).distinct().toList();
        List<String> out = new ArrayList<>(norm.size());
        if (norm.contains(w)) out.add(w);
        norm.stream().filter(o -> !o.equals(w)).sorted().forEach(out::add);
        return out;
    }

    /**
     * Se llama si la lista del servicio cambió o si los dominios propios difieren de la última regla escrita en este proceso (también la primera
     * vez tras arrancar). {@code specific|wildcard} si se reescribió; {@code skipped} sin S3 configurado o si el proveedor falló (no bloquea).
     */
    private String rewriteBucketCors(List<String> custom) {
        try {
            if (!storage.isConfigured()) return "skipped";
            String mode = storage.prepareBucketCors(custom);
            lastCorsCustom.set(custom);
            return mode;
        } catch (RuntimeException e) {
            log.warn("No se pudo reescribir la regla CORS del bucket con los dominios propios ({})", e.getClass().getSimpleName());
            return "skipped";
        }
    }

    /** Cada cambio (lista o bucket) y cada sincronización pedida por una persona; la periódica sin cambios no deja rastro (cada 10 min por instancia). */
    private void audit(boolean changed, boolean overflow, int count, int total, int max, String cors) {
        Optional<UUID> person = AuthenticatedPrincipal.find().map(AuthenticatedPrincipal::userId);
        UUID actor = person.orElse(TenantContext.PLATFORM);
        try {
            if (changed || person.isPresent() || !"skipped".equals(cors)) {
                settings.recordAudit(actor, "videoservice.origins.sync", null, "changed=" + changed + " count=" + count + " cors=" + cors);
            }
            if (!overflow) {
                lastOverflowTotal.set(-1);
            } else if (lastOverflowTotal.getAndSet(total) != total || changed) {
                log.warn("Hay {} orígenes deseados y el proyecto del servicio de vídeo admite {}: se registran los {} primeros", total, max, max);
                settings.recordAudit(actor, "videoservice.origins.overflow", null, "count=" + total + " max=" + max);
            }
        } catch (RuntimeException e) {
            log.warn("No se pudo auditar la sincronización de orígenes: {}", e.getClass().getSimpleName());
        }
    }
}
