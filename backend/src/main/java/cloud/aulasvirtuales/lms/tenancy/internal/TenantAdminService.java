package cloud.aulasvirtuales.lms.tenancy.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantSettingsSections;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import cloud.aulasvirtuales.lms.tenancy.TenantStatusChanged;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.TenantResolver;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Class: TenantAdminService
 *
 * Institution settings and status. The settings are a map by sections: the generic form only admits {@code password} and
 * {@code lockout} (flat objects of numbers or booleans); the {@code grading} section has its own endpoint and here only its
 * shape is validated. Every modification takes a row lock on the institution and discards the caches after the commit.
 */
@Service
@Transactional
public class TenantAdminService implements TenantSettingsSections {

    private static final Set<String> ALLOWED_SETTINGS = Set.of("password", "lockout");
    private static final Set<String> GRADING_KEYS = Set.of("scale", "passing", "courseMayOverride", "bands");
    private static final Set<String> LOCALES = Set.of("es", "en");

    private final TenantRepository tenants;
    private final TenantResolver resolver;
    private final ApplicationEventPublisher events;

    public TenantAdminService(TenantRepository tenants, TenantResolver resolver, ApplicationEventPublisher events) {
        this.tenants = tenants;
        this.resolver = resolver;
        this.events = events;
    }

    /**
     * Function: updateSettings
     *
     * Updates the institution in context. Null parameters are not modified. A {@code grading} section arriving in
     * {@code settings} is ignored and the stored one is kept.
     *
     * Parameters:
     *
     *    name             - New name, or null/blank to keep the current one.
     *    defaultLocale    - Default language, or null.
     *    supportedLocales - Supported languages (only {@code es} and {@code en}), or null.
     *    settings         - Complete settings map that replaces the previous one, or null.
     *
     * Returns:
     *
     *    The institution with the not-yet-committed state.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} if the languages or settings are not valid, or if the default language is not among the supported ones.
     */
    public TenantInfo updateSettings(String name, String defaultLocale, List<String> supportedLocales, Map<String, Object> settings) {
        Tenant t = tenants.findForUpdate(TenantContext.require()).orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));

        List<String> effectiveSupported = t.getSupportedLocales();
        if (supportedLocales != null) {
            Set<String> unique = new LinkedHashSet<>();
            for (String l : supportedLocales) {
                if (l == null || l.isBlank()) throw new DomainException(ErrorCode.VALIDATION);
                unique.add(l);
            }
            if (unique.isEmpty() || !LOCALES.containsAll(unique)) throw new DomainException(ErrorCode.VALIDATION);
            effectiveSupported = List.copyOf(unique);
        }
        String effectiveDefault = defaultLocale != null ? defaultLocale : t.getDefaultLocale();
        if (!effectiveSupported.contains(effectiveDefault)) throw new DomainException(ErrorCode.VALIDATION);
        // «grading» is only written through its endpoint (with its rules): the generic form may carry an old copy, so it is ignored
        Map<String, Object> effectiveSettings = null;
        if (settings != null) {
            effectiveSettings = new HashMap<>(settings);
            effectiveSettings.remove("grading");
            validateSettings(effectiveSettings);
            if (t.getSettings().get("grading") != null) effectiveSettings.put("grading", t.getSettings().get("grading"));
        }

        if (name != null && !name.isBlank()) t.rename(name.trim());
        t.setSupportedLocales(effectiveSupported);
        t.setDefaultLocale(effectiveDefault);
        if (effectiveSettings != null) t.setSettings(effectiveSettings);
        tenants.flush();
        resolver.evictAfterCommit(t.getId());
        return resolver.toInfo(t);   // not-yet-committed state: it does not go through the cache
    }

    /**
     * Function: put
     *
     * Replaces a single section of the settings, keeping the others, and validates the resulting set.
     *
     * Parameters:
     *
     *    section - Section name.
     *    value   - Section content.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} if the section is not allowed or its shape is invalid.
     */
    @Override
    public void put(String section, Map<String, Object> value) {
        Tenant t = tenants.findForUpdate(TenantContext.require()).orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
        Map<String, Object> merged = new HashMap<>(t.getSettings());
        merged.put(section, value);
        validateSettings(merged);
        t.setSettings(merged);
        tenants.flush();
        resolver.evictAfterCommit(t.getId());
    }

    /**
     * Each allowed section is a flat object whose values are numbers or booleans; {@code grading} is the exception: its shape
     * (scale, minimum, permission for courses and labeled bands) is checked here and the business rules are applied by the grader.
     */
    private static void validateSettings(Map<String, Object> settings) {
        for (Map.Entry<String, Object> section : settings.entrySet()) {
            if (!(section.getValue() instanceof Map<?, ?> values)) throw new DomainException(ErrorCode.VALIDATION);
            if ("grading".equals(section.getKey())) {
                validateGrading(values);
                continue;
            }
            if (!ALLOWED_SETTINGS.contains(section.getKey())) throw new DomainException(ErrorCode.VALIDATION);
            for (Map.Entry<?, ?> v : values.entrySet()) {
                if (!(v.getKey() instanceof String) || !(v.getValue() instanceof Number || v.getValue() instanceof Boolean)) {
                    throw new DomainException(ErrorCode.VALIDATION);
                }
            }
        }
    }

    private static void validateGrading(Map<?, ?> g) {
        for (Map.Entry<?, ?> e : g.entrySet()) {
            boolean ok = e.getKey() instanceof String k && GRADING_KEYS.contains(k) && switch (k) {
                case "scale", "passing" -> e.getValue() instanceof Number;
                case "courseMayOverride" -> e.getValue() instanceof Boolean;
                default -> e.getValue() instanceof List<?> bands && bands.stream().allMatch(TenantAdminService::isBand);
            };
            if (!ok) throw new DomainException(ErrorCode.VALIDATION);
        }
    }

    private static boolean isBand(Object o) {
        return o instanceof Map<?, ?> b && b.size() == 3 && b.get("from") instanceof Number && b.get("to") instanceof Number
                && b.get("label") instanceof String;
    }

    /**
     * Function: listAll
     *
     * Parameters:
     *
     *    pageable - Requested page.
     *
     * Returns:
     *
     *    The institutions of all states, for the platform administration.
     */
    @Transactional(readOnly = true)
    public Page<TenantInfo> listAll(Pageable pageable) {
        return tenants.findAll(pageable).map(t -> resolver.byId(t.getId()).orElseThrow());
    }

    /**
     * Function: setStatus
     *
     * Changes the institution's status. If it really changes, it publishes {@link TenantStatusChanged} after the commit (suspending cuts its
     * charges: the listeners belong to payments and memberships, which tenancy does not know).
     *
     * Parameters:
     *
     *    tenantId - Institution.
     *    status   - New status.
     *
     * Returns:
     *
     *    The updated institution.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if it does not exist.
     */
    public TenantInfo setStatus(UUID tenantId, TenantStatus status) {
        Tenant t = tenants.findById(tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        TenantStatus from = t.getStatus();
        t.setStatus(status);
        tenants.flush();
        resolver.evictAfterCommit(tenantId);
        if (status != from) publishAfterCommit(new TenantStatusChanged(tenantId, from, status));
        return resolver.toInfo(t);
    }

    /** After the caller's commit (listeners read what was committed); with no active transaction, immediately. */
    private void publishAfterCommit(TenantStatusChanged event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            events.publishEvent(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { events.publishEvent(event); }
        });
    }
}
