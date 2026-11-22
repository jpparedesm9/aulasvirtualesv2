package cloud.aulasvirtuales.lms.site.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.markdown.SafeUrlPolicy;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.site.SiteMaintenance;
import cloud.aulasvirtuales.lms.site.SiteMaintenanceState;
import cloud.aulasvirtuales.lms.site.internal.domain.SiteMaintenanceEntity;
import cloud.aulasvirtuales.lms.site.internal.repo.SiteMaintenanceRepository;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: MaintenanceService
 *
 * Modo mantenimiento por institución (spec §6). Regla única:
 * {@code active = platformHold || (enabled && (startsAt==null || now>=startsAt) && (endsAt==null || now<endsAt))}.
 * La caché guarda la configuración (no el resultado), de modo que el inicio y el fin de la ventana se aplican sin esperar a la
 * caducidad; cada escritura la invalida tras confirmar la transacción.
 */
@Service
public class MaintenanceService implements SiteMaintenance {

    public static final int MAX_TITLE = 200;
    public static final int MAX_MESSAGE = 2000;
    static final Duration CACHE_TTL = Duration.ofSeconds(5);
    private static final TypeReference<Map<String, String>> TEXTS = new TypeReference<>() { };

    /**
     * Class: Settings
     *
     * Ajustes tal como los ve la administración.
     */
    public record Settings(boolean enabled, Map<String, String> title, Map<String, String> message, Instant startsAt, Instant endsAt,
                           boolean showEndsAt, boolean platformHold, String platformHoldMessage, boolean active) { }

    /**
     * Class: Update
     *
     * Cuerpo de la actualización de la institución.
     */
    public record Update(boolean enabled, Map<String, String> title, Map<String, String> message, Instant startsAt, Instant endsAt, boolean showEndsAt) { }

    /**
     * Class: PublicState
     *
     * Estado público resuelto para un idioma; {@code window} permite recalcular {@code active} con otro reloj.
     */
    public record PublicState(boolean active, String title, String message, Instant endsAt, Window window) { }

    /**
     * Class: Window
     *
     * Ventana cruda: {@code active = hold || (enabled && (startsAt==null || now>=startsAt) && (endsAt==null || now<endsAt))}. Solo dice si hay
     * mantenimiento programado (las fechas van nulas cuando la institución lo tiene apagado); no lleva textos ni datos de quién lo cambió.
     */
    public record Window(boolean hold, boolean enabled, Instant startsAt, Instant endsAt) { }

    /**
     * Class: Snapshot
     *
     * Copia inmutable de la fila (lo que se cachea).
     */
    record Snapshot(boolean enabled, Map<String, String> title, Map<String, String> message, Instant startsAt, Instant endsAt,
                    boolean showEndsAt, boolean hold, String holdMessage, String defaultLocale) {

        boolean active(Instant now) {
            return hold || (enabled && (startsAt == null || !now.isBefore(startsAt)) && (endsAt == null || now.isBefore(endsAt)));
        }
    }

    private final SiteMaintenanceRepository repo;
    private final TenantLookup tenants;
    private final Messages messages;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Cache<UUID, Snapshot> cache = Caffeine.newBuilder().expireAfterWrite(CACHE_TTL).maximumSize(10_000).build();

    @Autowired
    public MaintenanceService(SiteMaintenanceRepository repo, TenantLookup tenants, Messages messages, ObjectMapper mapper) {
        this(repo, tenants, messages, mapper, Clock.systemUTC());
    }

    public MaintenanceService(SiteMaintenanceRepository repo, TenantLookup tenants, Messages messages, ObjectMapper mapper, Clock clock) {
        this.repo = repo;
        this.tenants = tenants;
        this.messages = messages;
        this.mapper = mapper;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ estado

    /**
     * Function: state
     *
     * Estado en {@code now} leyendo la base (sin caché), en el idioma por defecto de la institución.
     */
    public SiteMaintenanceState state(UUID tenantId, Instant now) {
        return render(load(tenantId), now, null);
    }

    /**
     * Function: stateCached
     *
     * Estado actual con la configuración cacheada 5 s; se refresca al escribir con {@link #invalidate}.
     */
    public SiteMaintenanceState stateCached(UUID tenantId) {
        return render(snapshot(tenantId), clock.instant(), null);
    }

    /**
     * Function: stateCached
     *
     * Como {@link #stateCached(UUID)} pero con los textos en el idioma pedido ({@code null}: el de la institución).
     */
    public SiteMaintenanceState stateCached(UUID tenantId, String language) {
        return render(snapshot(tenantId), clock.instant(), language);
    }

    /**
     * Function: isActive
     *
     * Chequeo barato para el camino caliente: solo la regla sobre la configuración cacheada, sin resolver textos ni idiomas.
     */
    public boolean isActive(UUID tenantId) {
        return snapshot(tenantId).active(clock.instant());
    }

    @Override
    public SiteMaintenanceState current(UUID tenantId) { return stateCached(tenantId); }

    public void invalidate(UUID tenantId) { cache.invalidate(tenantId); }

    /**
     * Function: publicState
     *
     * Estado público de la institución actual para el idioma pedido (respaldo: el idioma por defecto). Sin institución (host de
     * plataforma o sin contexto) no hay mantenimiento que mostrar: devuelve el estado inactivo en lugar de fallar.
     */
    public PublicState publicState(Locale locale) {
        UUID tenantId = TenantContext.current().filter(id -> !id.equals(TenantContext.PLATFORM)).orElse(null);
        Snapshot s = tenantId == null ? new Snapshot(false, Map.of(), Map.of(), null, null, false, false, null, "es") : snapshot(tenantId);
        SiteMaintenanceState st = render(s, clock.instant(), locale.getLanguage());
        Window w = new Window(s.hold(), s.enabled(), s.enabled() ? s.startsAt() : null, s.enabled() ? s.endsAt() : null);
        return new PublicState(st.active(), st.title(), st.message(), st.active() && st.showEndsAt() ? st.endsAt() : null, w);
    }

    // ------------------------------------------------------------------ administración de la institución

    @Transactional(readOnly = true)
    public Settings current() {
        UUID id = TenantContext.require();
        return settings(repo.findById(id).map(this::snapshot).orElseGet(() -> emptySnapshot(id)));
    }

    /**
     * Function: update
     *
     * Guarda la configuración de mantenimiento de la institución actual. Los textos (título y mensaje) se validan por idioma
     * soportado; al activarlo, título y mensaje en el idioma por defecto son obligatorios, y {@code endsAt} debe ser posterior a
     * {@code startsAt}. La caché se invalida tras confirmar la transacción.
     */
    @Transactional
    public Settings update(Update u, UUID actor) {
        UUID id = TenantContext.require();
        TenantInfo tenant = tenants.require();
        Set<String> locales = new HashSet<>(tenant.supportedLocales());
        locales.add(tenant.defaultLocale());
        Map<String, String> title = texts("title", u.title(), MAX_TITLE, false, locales);
        Map<String, String> message = texts("message", u.message(), MAX_MESSAGE, true, locales);
        if (u.enabled()) {
            for (String field : List.of("title", "message")) {
                Map<String, String> m = field.equals("title") ? title : message;
                if (!m.containsKey(tenant.defaultLocale())) throw invalid(field + "." + tenant.defaultLocale() + ": required");
            }
        }
        if (u.startsAt() != null && u.endsAt() != null && !u.endsAt().isAfter(u.startsAt())) throw invalid("endsAt: must be after startsAt");
        SiteMaintenanceEntity m = row(id);
        m.update(u.enabled(), mapper.writeValueAsString(title), mapper.writeValueAsString(message), u.startsAt(), u.endsAt(), u.showEndsAt(), actor);
        invalidateAfterCommit(id);
        return settings(snapshot(m));
    }

    // ------------------------------------------------------------------ retención de plataforma

    @Transactional(readOnly = true)
    public HoldState hold() {
        SiteMaintenanceEntity m = repo.findById(TenantContext.require()).orElse(null);
        return m == null ? new HoldState(false, null) : new HoldState(m.isPlatformHold(), m.getPlatformHoldMessage());
    }

    public record HoldState(boolean hold, String message) { }

    /**
     * Function: setHold
     *
     * Activa o libera la retención de plataforma (mantenimiento impuesto desde la plataforma, que no depende de la ventana de la
     * institución). El mensaje opcional se recorta, admite como máximo {@code MAX_MESSAGE} caracteres y se valida como Markdown.
     */
    @Transactional
    public HoldState setHold(boolean hold, String message) {
        UUID id = TenantContext.require();
        String text = message == null || message.isBlank() ? null : message.strip();
        if (hold && text != null) {
            if (text.codePointCount(0, text.length()) > MAX_MESSAGE) throw invalid("message: too long");
            checkMarkdown("message", text);
        }
        SiteMaintenanceEntity m = row(id);
        m.setPlatformHold(hold, text, null);   // updated_by referencia app_user: el administrador de plataforma queda en la auditoría
        invalidateAfterCommit(id);
        return new HoldState(m.isPlatformHold(), m.getPlatformHoldMessage());
    }

    // ------------------------------------------------------------------ interno

    private Snapshot snapshot(UUID tenantId) {
        Snapshot s = cache.getIfPresent(tenantId);
        if (s == null) {
            s = load(tenantId);
            cache.put(tenantId, s);
        }
        return s;
    }

    private Snapshot load(UUID tenantId) {
        return TenantContext.runAs(tenantId, () -> repo.findById(tenantId).map(this::snapshot).orElseGet(() -> emptySnapshot(tenantId)));
    }

    private Snapshot emptySnapshot(UUID tenantId) {
        return new Snapshot(false, Map.of(), Map.of(), null, null, false, false, null, defaultLocale(tenantId));
    }

    private Snapshot snapshot(SiteMaintenanceEntity m) {
        return new Snapshot(m.isEnabled(), parse(m.getTitle()), parse(m.getMessage()), m.getStartsAt(), m.getEndsAt(), m.isShowEndsAt(),
                m.isPlatformHold(), m.getPlatformHoldMessage(), defaultLocale(m.getId()));
    }

    private String defaultLocale(UUID tenantId) {
        return tenants.byId(tenantId).map(TenantInfo::defaultLocale).orElse("es");
    }

    private Map<String, String> parse(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            Map<String, String> m = mapper.readValue(json, TEXTS);
            return m == null ? Map.of() : m;
        } catch (RuntimeException e) {
            return Map.of();        // un valor corrupto no debe tumbar la institución: se trata como sin texto
        }
    }

    private Settings settings(Snapshot s) {
        return new Settings(s.enabled(), s.title(), s.message(), s.startsAt(), s.endsAt(), s.showEndsAt(), s.hold(), s.holdMessage(),
                s.active(clock.instant()));
    }

    /**
     * Textos en el idioma pedido (si hay), si no en el por defecto de la institución; nunca nulos cuando está activo.
     * Durante una retención de plataforma con mensaje, el público ve el título neutro y ese mensaje (la plataforma fija el motivo,
     * spec §5): los textos que la institución dejó guardados no lo tapan. El fin ({@code endsAt}) solo sale de la ventana propia de la
     * institución cuando está activa, sin retención y con el fin en el futuro; si no, es nulo ({@code Retry-After} por defecto).
     */
    private SiteMaintenanceState render(Snapshot s, Instant now, String language) {
        boolean active = s.active(now);
        String lang = language == null ? s.defaultLocale() : language;
        Locale locale = Locale.forLanguageTag(lang);
        boolean holdText = s.hold() && s.holdMessage() != null && !s.holdMessage().isBlank();
        String title = holdText ? null : pick(s.title(), lang, s.defaultLocale());
        String message = holdText ? s.holdMessage() : pick(s.message(), lang, s.defaultLocale());
        if (title == null) title = messages.get(locale, "site.maintenance.default-title");
        if (message == null) message = messages.get(locale, "site.maintenance.default-message");
        boolean ownWindow = !s.hold() && active && s.endsAt() != null && s.endsAt().isAfter(now);
        Instant endsAt = ownWindow ? s.endsAt() : null;
        return new SiteMaintenanceState(active, title, message, endsAt, ownWindow && s.showEndsAt());
    }

    private static String pick(Map<String, String> texts, String lang, String fallback) {
        String v = texts.get(lang);
        if (v == null || v.isBlank()) v = texts.get(fallback);
        return v == null || v.isBlank() ? null : v;
    }

    private Map<String, String> texts(String field, Map<String, String> in, int max, boolean markdown, Set<String> locales) {
        Map<String, String> out = new LinkedHashMap<>();
        if (in == null) return out;
        for (Map.Entry<String, String> e : in.entrySet()) {
            String key = e.getKey();
            if (key == null || !locales.contains(key)) throw invalid(field + "." + key + ": unsupported locale");
            String v = e.getValue() == null ? "" : e.getValue().strip();
            if (v.isEmpty()) continue;
            if (v.codePointCount(0, v.length()) > max) throw invalid(field + "." + key + ": too long");
            if (markdown) checkMarkdown(field + "." + key, v);
            out.put(key, v);
        }
        return out;
    }

    private static void checkMarkdown(String path, String text) {
        List<String> bad = SafeUrlPolicy.unsafeMarkdownLinks(text);
        if (!bad.isEmpty()) throw invalid(path + ": unsafe link or markup");
    }

    private static DomainException invalid(String detail) { return new DomainException(ErrorCode.VALIDATION, detail); }

    private SiteMaintenanceEntity row(UUID id) {
        repo.insertIfAbsent(id);
        return repo.lockById(id).orElseThrow(() -> new DomainException(ErrorCode.INTERNAL_ERROR));
    }

    /** Invalida ahora y otra vez al confirmar: una lectura concurrente antes del commit no deja el valor viejo en la caché. */
    private void invalidateAfterCommit(UUID id) {
        cache.invalidate(id);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) { cache.invalidate(id); }
            });
        }
    }
}
