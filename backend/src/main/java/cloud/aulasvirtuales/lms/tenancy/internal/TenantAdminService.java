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
 * Ajustes y estado de las instituciones. Los ajustes son un mapa por secciones: el formulario genérico solo admite {@code password} y
 * {@code lockout} (objetos planos de números o booleanos); la sección {@code grading} tiene su propio endpoint y aquí solo se valida su
 * forma. Toda modificación toma bloqueo de fila sobre la institución y descarta las cachés tras el commit.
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
     * Actualiza la institución en contexto. Los parámetros nulos no se modifican. La sección {@code grading} que llegue en
     * {@code settings} se ignora y se conserva la guardada.
     *
     * Parameters:
     *
     *    name             - Nuevo nombre, o null/blanco para conservar el actual.
     *    defaultLocale    - Idioma por defecto, o null.
     *    supportedLocales - Idiomas admitidos (solo {@code es} y {@code en}), o null.
     *    settings         - Mapa completo de ajustes que reemplaza al anterior, o null.
     *
     * Returns:
     *
     *    La institución con el estado aún sin confirmar.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} si los idiomas o los ajustes no son válidos, o si el idioma por defecto no está entre los admitidos.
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
        // «grading» solo se escribe por su endpoint (con sus reglas): el formulario genérico puede traer una copia vieja, así que se ignora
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
        return resolver.toInfo(t);   // estado aún sin confirmar: no pasa por la caché
    }

    /**
     * Function: put
     *
     * Reemplaza una sola sección de los ajustes, conservando las demás, y valida el conjunto resultante.
     *
     * Parameters:
     *
     *    section - Nombre de la sección.
     *    value   - Contenido de la sección.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} si la sección no está permitida o su forma es inválida.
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
     * Cada sección permitida es un objeto plano cuyos valores son números o booleanos; {@code grading} es la excepción: su forma
     * (escala, mínima, permiso a los cursos y bandas con etiqueta) se comprueba aquí y las reglas de negocio las aplica el calificador.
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
     *    pageable - Página pedida.
     *
     * Returns:
     *
     *    Las instituciones de todos los estados, para la administración de la plataforma.
     */
    @Transactional(readOnly = true)
    public Page<TenantInfo> listAll(Pageable pageable) {
        return tenants.findAll(pageable).map(t -> resolver.byId(t.getId()).orElseThrow());
    }

    /**
     * Function: setStatus
     *
     * Cambia el estado de la institución. Si cambia de verdad, publica {@link TenantStatusChanged} tras el commit (suspender corta sus
     * cobros: los oyentes son de cobros y membresías, que tenancy no conoce).
     *
     * Parameters:
     *
     *    tenantId - Institución.
     *    status   - Estado nuevo.
     *
     * Returns:
     *
     *    La institución actualizada.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si no existe.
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

    /** Tras el commit de quien llama (los oyentes leen lo confirmado); sin transacción activa, al instante. */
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
