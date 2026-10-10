package cloud.aulasvirtuales.lms.ai.internal.catalog;

import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog.Assignment;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.springframework.stereotype.Component;

/** Resuelve la sección a un plan. Primario ausente o inactivo = AI_NOT_CONFIGURED; respaldo inactivo = sin respaldo. */
@Component
public class AiRouter {

    private final AiCatalog catalog;

    public AiRouter(AiCatalog catalog) { this.catalog = catalog; }

    public AiPlan resolve(AiSlot slot) {
        Assignment a = catalog.assignments().get(slot);
        if (a == null || a.primaryId() == null) throw new DomainException(ErrorCode.AI_NOT_CONFIGURED);
        AiModelSpec primary = catalog.byId(a.primaryId()).filter(AiModelSpec::active)
                .orElseThrow(() -> new DomainException(ErrorCode.AI_NOT_CONFIGURED));
        AiModelSpec fallback = a.fallbackId() == null ? null : catalog.byId(a.fallbackId()).filter(AiModelSpec::active).orElse(null);
        return new AiPlan(slot, primary, fallback, a.temperature(), a.maxTokens());
    }
}
