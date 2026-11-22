package cloud.aulasvirtuales.lms.tenancy;

import java.util.Map;

/**
 * Interface: TenantSettingsSections
 *
 * Write of a single section of the settings of the institution in context, without touching the others (the {@code PUT /api/tenant/settings}
 * replaces the entire map). The section is validated with the same rules as that endpoint; the tenant's cache is discarded on commit.
 */
public interface TenantSettingsSections {
    /**
     * Function: put
     *
     * Parameters:
     *
     *    section - Section name (e.g. {@code grading}).
     *    value   - Complete content of the section; it replaces the previous one.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} if the section or its shape are not valid.
     */
    void put(String section, Map<String, Object> value);
}
