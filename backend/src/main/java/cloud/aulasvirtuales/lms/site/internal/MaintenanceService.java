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
 * Per-institution maintenance mode (spec §6). Single rule:
 * {@code active = platformHold || (enabled && (startsAt==null || now>=startsAt) && (endsAt==null || now<endsAt))}.
 * The cache stores the configuration (not the result), so that the start and end of the window apply without waiting for
 * expiry; every write invalidates it after the transaction commits.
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
     * Settings as the administration sees them.
     */
    public record Settings(boolean enabled, Map<String, String> title, Map<String, String> message, Instant startsAt, Instant endsAt,
                           boolean showEndsAt, boolean platformHold, String platformHoldMessage, boolean active) { }

    /**
     * Class: Update
     *
     * Body of the institution's update.
     */
    public record Update(boolean enabled, Map<String, String> title, Map<String, String> message, Instant startsAt, Instant endsAt, boolean showEndsAt) { }

    /**
     * Class: PublicState
     *
     * Public state resolved for a language; {@code window} lets {@code active} be recomputed with another clock.
     */
    public record PublicState(boolean active, String title, String message, Instant endsAt, Window window) { }

    /**
     * Class: Window
     *
     * Raw window: {@code active = hold || (enabled && (startsAt==null || now>=startsAt) && (endsAt==null || now<endsAt))}. It only says whether there is
     * scheduled maintenance (the dates are null when the institution has it turned off); it carries no texts or data about who changed it.
     */
    public record Window(boolean hold, boolean enabled, Instant startsAt, Instant endsAt) { }

    /**
     * Class: Snapshot
     *
     * Immutable copy of the row (what is cached).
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

    // ------------------------------------------------------------------ state

    /**
     * Function: state
     *
     * State at {@code now} reading the database (no cache), in the institution's default language.
     */
    public SiteMaintenanceState state(UUID tenantId, Instant now) {
        return render(load(tenantId), now, null);
    }

    /**
     * Function: stateCached
     *
     * Current state with the configuration cached for 5 s; it is refreshed on write with {@link #invalidate}.
     */
    public SiteMaintenanceState stateCached(UUID tenantId) {
        return render(snapshot(tenantId), clock.instant(), null);
    }

    /**
     * Function: stateCached
     *
     * Like {@link #stateCached(UUID)} but with the texts in the requested language ({@code null}: the institution's).
     */
    public SiteMaintenanceState stateCached(UUID tenantId, String language) {
        return render(snapshot(tenantId), clock.instant(), language);
    }

    /**
     * Function: isActive
     *
     * Cheap check for the hot path: only the rule over the cached configuration, without resolving texts or languages.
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
     * Public state of the current institution for the requested language (fallback: the default language). Without an institution (platform
     * host or no context) there is no maintenance to show: it returns the inactive state instead of failing.
     */
    public PublicState publicState(Locale locale) {
        UUID tenantId = TenantContext.current().filter(id -> !id.equals(TenantContext.PLATFORM)).orElse(null);
        Snapshot s = tenantId == null ? new Snapshot(false, Map.of(), Map.of(), null, null, false, false, null, "es") : snapshot(tenantId);
        SiteMaintenanceState st = render(s, clock.instant(), locale.getLanguage());
        Window w = new Window(s.hold(), s.enabled(), s.enabled() ? s.startsAt() : null, s.enabled() ? s.endsAt() : null);
        return new PublicState(st.active(), st.title(), st.message(), st.active() && st.showEndsAt() ? st.endsAt() : null, w);
    }

    // ------------------------------------------------------------------ institution administration

    @Transactional(readOnly = true)
    public Settings current() {
        UUID id = TenantContext.require();
        return settings(repo.findById(id).map(this::snapshot).orElseGet(() -> emptySnapshot(id)));
    }

    /**
     * Function: update
     *
     * Saves the current institution's maintenance configuration. The texts (title and message) are validated per supported
     * language; when enabling it, title and message in the default language are required, and {@code endsAt} must be after
     * {@code startsAt}. The cache is invalidated after the transaction commits.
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

    // ------------------------------------------------------------------ platform hold

    @Transactional(readOnly = true)
    public HoldState hold() {
        SiteMaintenanceEntity m = repo.findById(TenantContext.require()).orElse(null);
        return m == null ? new HoldState(false, null) : new HoldState(m.isPlatformHold(), m.getPlatformHoldMessage());
    }

    public record HoldState(boolean hold, String message) { }

    /**
     * Function: setHold
     *
     * Turns the platform hold on or off (maintenance imposed from the platform, which does not depend on the institution's
     * window). The optional message is trimmed, admits at most {@code MAX_MESSAGE} characters and is validated as Markdown.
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
        m.setPlatformHold(hold, text, null);   // updated_by references app_user: the platform administrator is left in the audit
        invalidateAfterCommit(id);
        return new HoldState(m.isPlatformHold(), m.getPlatformHoldMessage());
    }

    // ------------------------------------------------------------------ internal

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
            return Map.of();        // a corrupt value must not bring the institution down: it is treated as no text
        }
    }

    private Settings settings(Snapshot s) {
        return new Settings(s.enabled(), s.title(), s.message(), s.startsAt(), s.endsAt(), s.showEndsAt(), s.hold(), s.holdMessage(),
                s.active(clock.instant()));
    }

    /**
     * Texts in the requested language (if any), otherwise in the institution's default; never null when active.
     * During a platform hold with a message, the public sees the neutral title and that message (the platform sets the reason,
     * spec §5): the texts the institution left stored do not cover it. The end ({@code endsAt}) only comes from the institution's own window
     * when it is active, without a hold and with the end in the future; otherwise, it is null ({@code Retry-After} by default).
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

    /** Invalidates now and again on commit: a concurrent read before the commit does not leave the old value in the cache. */
    private void invalidateAfterCommit(UUID id) {
        cache.invalidate(id);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) { cache.invalidate(id); }
            });
        }
    }
}
