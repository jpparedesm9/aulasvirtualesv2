package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

public record TenantRegistrationResult(UUID tenantId, String slug, String loginUrl, CustomDomainInstructions customDomain) {
    public record CustomDomainInstructions(String hostname, String status, String txtRecordName, String txtRecordValue) { }
}
