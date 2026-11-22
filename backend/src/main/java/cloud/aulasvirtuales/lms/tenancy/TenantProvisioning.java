package cloud.aulasvirtuales.lms.tenancy;

/**
 * Interface: TenantProvisioning
 *
 * Public API for institution sign-up.
 */
public interface TenantProvisioning {

    /**
     * Function: register
     *
     * Creates a complete institution with its administrator and leaves it ACTIVE.
     *
     * Parameters:
     *
     *    registration - Registration data.
     *
     * Returns:
     *
     *    The identifier, the sign-in URL and, if a custom domain was requested, the DNS instructions to verify it.
     *
     * Throws:
     *
     *    DomainException with {@code SLUG_INVALID}, {@code SLUG_TAKEN}, {@code DOMAIN_INVALID} or {@code DOMAIN_TAKEN}, or those thrown by the
     *    initializers when validating the administrator.
     */
    TenantRegistrationResult register(TenantRegistration registration);

    /**
     * Function: isSlugAvailable
     *
     * Parameters:
     *
     *    slug - Proposed identifier.
     *
     * Returns:
     *
     *    true if it is valid and not used by another institution or by an existing hostname.
     */
    boolean isSlugAvailable(String slug);
}
