package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import cloud.aulasvirtuales.lms.storage.ExtraCorsOrigins;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.List;
import org.springframework.stereotype.Component;

/** Los dominios propios verificados entran en la regla CORS del bucket al pulsar «Preparar bucket» (spec §3.8). */
@Component
class VerifiedDomainCorsOrigins implements ExtraCorsOrigins {

    private final TenantLookup tenants;

    VerifiedDomainCorsOrigins(TenantLookup tenants) {
        this.tenants = tenants;
    }

    @Override
    public List<String> origins() {
        return tenants.verifiedCustomHostnames().stream().map(h -> "https://" + h).toList();
    }
}
