package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

/** {@code coupon} es nulo si no se envió código o no se pudo canjear (ADR-0102). */
public record TenantRegistrationResult(UUID tenantId, String slug, String loginUrl, CustomDomainInstructions customDomain, RegistrationCoupons.Granted coupon) {
    public TenantRegistrationResult(UUID tenantId, String slug, String loginUrl, CustomDomainInstructions customDomain) {
        this(tenantId, slug, loginUrl, customDomain, null);
    }
    public record CustomDomainInstructions(String hostname, String status, String txtRecordName, String txtRecordValue) { }
}
