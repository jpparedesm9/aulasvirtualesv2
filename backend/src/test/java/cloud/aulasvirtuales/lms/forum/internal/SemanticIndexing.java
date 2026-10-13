package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.springframework.context.ApplicationContext;

/** Pruebas fuera del paquete: una pasada del indexado semántico ({@link SemanticIndexJobs}, interno) para una institución. */
public final class SemanticIndexing {

    private SemanticIndexing() { }

    public static void tick(ApplicationContext context, UUID tenantId) {
        SemanticIndexJobs jobs = context.getBean(SemanticIndexJobs.class);
        TenantContext.runAs(tenantId, jobs::tick);
    }
}
