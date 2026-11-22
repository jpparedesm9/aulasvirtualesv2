package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: TenantLookup
 *
 * Public API for institution lookup and host resolution. Responses are cached for 60 seconds (negative ones too); after
 * modifying an institution {@link #evict(UUID)} must be called. Only ACTIVE institutions resolve (PENDING and SUSPENDED ones are
 * treated as non-existent), except for {@link #resolveHostForVerification(String)}.
 */
public interface TenantLookup {

    /**
     * Function: current
     *
     * Returns:
     *
     *    The institution of the current {@code TenantContext}; empty if the context is the platform one or there is none.
     */
    Optional<TenantInfo> current();

    /**
     * Function: require
     *
     * Returns:
     *
     *    The institution of the current context.
     *
     * Throws:
     *
     *    DomainException with {@code TENANT_REQUIRED} if there is no institution in the context.
     */
    TenantInfo require();

    /**
     * Function: byId
     *
     * Parameters:
     *
     *    tenantId - Institution.
     *
     * Returns:
     *
     *    Its information (in any state), or empty if it does not exist.
     */
    Optional<TenantInfo> byId(UUID tenantId);

    /**
     * Function: resolveHost
     *
     * Returns the tenant whose VERIFIED domain matches the normalized host; empty if it is a platform host or unknown.
     *
     * Parameters:
     *
     *    normalizedHost - Host in lowercase and without a port.
     *
     * Returns:
     *
     *    The ACTIVE institution that owns the host, or empty.
     */
    Optional<UUID> resolveHost(String normalizedHost);
    /**
     * Function: resolveHostForVerification
     *
     * Like {@link #resolveHost} but it also accepts {@code SUSPENDED} institutions (never {@code PENDING} ones): only for the public
     * certificate verification (front C spec §10), which keeps working with the suspended institution. Own cache.
     *
     * Parameters:
     *
     *    normalizedHost - Host in lowercase and without a port.
     *
     * Returns:
     *
     *    The ACTIVE or SUSPENDED institution that owns the host, or empty.
     */
    Optional<UUID> resolveHostForVerification(String normalizedHost);
    /**
     * Function: activeTenantIds
     *
     * Returns:
     *
     *    Ids of the active institutions (for scheduled tasks that walk through all the tenants).
     */
    List<UUID> activeTenantIds();
    /**
     * Function: verifiedCustomHostnames
     *
     * Hostnames of the {@code VERIFIED} custom domains ({@code CUSTOM}) of the active institutions, of all of them (global read: the domains
     * table has no RLS), sorted and without duplicates. The platform's subdomains are not included: the base domain's wildcard already covers them.
     */
    List<String> verifiedCustomHostnames();
    /**
     * Function: evict
     *
     * Discards the tenant's cached information (after modifying its settings outside the usual administration).
     *
     * Parameters:
     *
     *    tenantId - Modified institution.
     */
    void evict(UUID tenantId);
    /**
     * Function: isPlatformHost
     *
     * Parameters:
     *
     *    normalizedHost - Host in lowercase and without a port.
     *
     * Returns:
     *
     *    true if it is one of the configured platform hosts ({@code app.tenancy.platform-hosts}), not an institution's.
     */
    boolean isPlatformHost(String normalizedHost);
}
