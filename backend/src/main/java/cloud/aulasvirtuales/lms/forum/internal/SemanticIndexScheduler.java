package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.shared.db.SessionTryLock;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Lanza el indexado de la búsqueda semántica institución por institución cada {@code app.forum.semantic.tick} (apagado con
 * app.scheduling.enabled=false o app.forum.semantic.enabled=false). El fallo de una institución no detiene a las demás y solo se
 * registra la clase de la excepción. Se omiten las instituciones cuyo plan no incluye IA (spec cobros A §8). Cada institución se indexa en una sola réplica a la vez ({@link SessionTryLock}, clave {@code forum-semantic:<institución>}): sin el candado, las dos réplicas mandaban los mismos lotes al proveedor de embeddings y se pagaban dos veces.
 */
@Component
@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
class SemanticIndexScheduler {
    private static final Logger log = LoggerFactory.getLogger(SemanticIndexScheduler.class);

    private final TenantLookup tenants;
    private final SemanticIndexJobs jobs;
    private final SemanticProperties props;
    private final Entitlements entitlements;
    private final SessionTryLock locks;

    /** Sin candado entre réplicas: para las pruebas que lo construyen a mano. */
    SemanticIndexScheduler(TenantLookup tenants, SemanticIndexJobs jobs, SemanticProperties props, Entitlements entitlements) {
        this(tenants, jobs, props, entitlements, SessionTryLock.UNLOCKED);
    }

    @Autowired
    SemanticIndexScheduler(TenantLookup tenants, SemanticIndexJobs jobs, SemanticProperties props, Entitlements entitlements, SessionTryLock locks) {
        this.locks = locks;
        this.tenants = tenants;
        this.jobs = jobs;
        this.props = props;
        this.entitlements = entitlements;
    }

    @Scheduled(fixedDelayString = "${app.forum.semantic.tick:PT2M}", initialDelayString = "${app.forum.semantic.initial-delay:PT2M}")
    void tick() {
        if (!props.enabled()) return;
        for (UUID tenantId : tenants.activeTenantIds()) {
            try {
                if (!entitlements.current(tenantId).aiEnabled()) continue;   // sin plan de pago no se gasta IA (spec cobros A §8)
                locks.runWithTryLock("forum-semantic:" + tenantId, () -> TenantContext.runAs(tenantId, jobs::tick));
            } catch (RuntimeException e) {
                log.warn("Indexado semántico del foro fallido para el tenant {}: {}", tenantId, e.getClass().getName());
            }
        }
    }
}
