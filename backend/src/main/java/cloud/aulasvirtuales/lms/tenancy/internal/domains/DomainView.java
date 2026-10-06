package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import cloud.aulasvirtuales.lms.tenancy.internal.domain.DomainKind;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.provisioning.TenantProvisioningService;
import java.time.Instant;
import java.util.UUID;

public record DomainView(UUID id, String hostname, String kind, boolean primary, String verificationStatus,
                         String txtRecordName, String txtRecordValue, Instant verifiedAt) {
    static DomainView of(TenantDomain d) {
        boolean pendingCustom = d.getKind() == DomainKind.CUSTOM && !d.isVerified();
        return new DomainView(d.getId(), d.getHostname(), d.getKind().name(), d.isPrimary(), d.getVerificationStatus().name(),
                pendingCustom ? TenantProvisioningService.TXT_PREFIX + d.getHostname() : null,
                pendingCustom ? d.getVerificationToken() : null, d.getVerifiedAt());
    }
}
