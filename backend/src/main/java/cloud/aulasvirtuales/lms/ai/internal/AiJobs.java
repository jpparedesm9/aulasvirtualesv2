package cloud.aulasvirtuales.lms.ai.internal;

import cloud.aulasvirtuales.lms.ai.internal.cache.ChatCache;
import cloud.aulasvirtuales.lms.ai.internal.cache.EmbeddingCache;
import cloud.aulasvirtuales.lms.ai.internal.capacity.AiLeases;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Barrido de caducados: leases, embeddings (global) y caché de chat (por institución, por la RLS). */
@Component
public class AiJobs {
    private static final Logger log = LoggerFactory.getLogger(AiJobs.class);

    private final AiLeases leases;
    private final EmbeddingCache embeddings;
    private final ChatCache chat;
    private final TenantLookup tenants;

    public AiJobs(AiLeases leases, EmbeddingCache embeddings, ChatCache chat, TenantLookup tenants) {
        this.leases = leases;
        this.embeddings = embeddings;
        this.chat = chat;
        this.tenants = tenants;
    }

    /** @return filas borradas (todas las tablas). */
    public int sweep() {
        int n = leases.sweepExpired() + embeddings.sweep();
        for (UUID t : tenants.activeTenantIds()) {
            try {
                n += TenantContext.runAs(t, chat::sweepCurrentTenant);
            } catch (RuntimeException e) {
                log.warn("Barrido de caché de IA fallido para el tenant {}: {}", t, e.getClass().getSimpleName());
            }
        }
        return n;
    }
}
