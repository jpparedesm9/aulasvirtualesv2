package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

/**
 * Class: TenantRegistrationResult
 *
 * Result of registering an institution.
 *
 * Parameters:
 *
 *    tenantId     - Created institution.
 *    slug         - Normalized identifier (lowercase).
 *    loginUrl     - Sign-in URL (HTTPS, platform subdomain).
 *    customDomain - Instructions to verify the custom domain, or null if none was requested.
 *    coupon       - Plan granted by the coupon; null if no code was sent or it could not be redeemed (ADR-0102).
 */
public record TenantRegistrationResult(UUID tenantId, String slug, String loginUrl, CustomDomainInstructions customDomain, RegistrationCoupons.Granted coupon) {
    public TenantRegistrationResult(UUID tenantId, String slug, String loginUrl, CustomDomainInstructions customDomain) {
        this(tenantId, slug, loginUrl, customDomain, null);
    }
    /**
     * Class: CustomDomainInstructions
     *
     * TXT record that the institution must publish to verify its custom domain.
     *
     * Parameters:
     *
     *    hostname       - Requested custom domain.
     *    status         - Initial status ({@code PENDING}).
     *    txtRecordName  - Fully qualified name of the TXT record.
     *    txtRecordValue - Value it must contain.
     */
    public record CustomDomainInstructions(String hostname, String status, String txtRecordName, String txtRecordValue) { }
}
