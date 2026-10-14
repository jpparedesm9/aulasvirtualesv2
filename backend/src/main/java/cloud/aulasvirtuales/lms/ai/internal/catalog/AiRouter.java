package cloud.aulasvirtuales.lms.ai.internal.catalog;

import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog.Assignment;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Resuelve la sección a un plan. Primario ausente o inactivo = AI_NOT_CONFIGURED; respaldos inactivos se omiten conservando el orden.
 * Embeddings nunca tiene respaldo: un índice vectorial usa un solo modelo (vectores de otro modelo no son comparables). */
@Component
public class AiRouter {

    private final AiCatalog catalog;

    public AiRouter(AiCatalog catalog) { this.catalog = catalog; }

    public AiPlan resolve(AiSlot slot) {
        Assignment a = catalog.assignments().get(slot);
        if (a == null || a.primaryId() == null) throw new DomainException(ErrorCode.AI_NOT_CONFIGURED);
        AiModelSpec primary = catalog.byId(a.primaryId()).filter(AiModelSpec::active)
                .orElseThrow(() -> new DomainException(ErrorCode.AI_NOT_CONFIGURED));
        List<AiModelSpec> fallbacks = slot == AiSlot.EMBEDDING ? List.of()
                : a.fallbackIds().stream().distinct().filter(id -> !id.equals(primary.id()))
                        .map(id -> catalog.byId(id).filter(AiModelSpec::active).filter(m -> m.kind() == AiModelSpec.Kind.CHAT)).flatMap(Optional::stream).toList();
        return new AiPlan(slot, primary, fallbacks, a.temperature(), a.maxTokens());
    }
}
