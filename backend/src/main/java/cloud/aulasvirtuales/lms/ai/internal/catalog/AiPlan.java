package cloud.aulasvirtuales.lms.ai.internal.catalog;

import cloud.aulasvirtuales.lms.ai.AiSlot;
import java.util.ArrayList;
import java.util.List;

/** Lo que el gateway necesita para una sección: primario, respaldos activos en orden de prioridad y parámetros por defecto. */
public record AiPlan(AiSlot slot, AiModelSpec primary, List<AiModelSpec> fallbacks, double temperature, Integer maxTokens) {

    /** Primario seguido de los respaldos activos, en orden. */
    public List<AiModelSpec> chain() {
        List<AiModelSpec> all = new ArrayList<>(fallbacks.size() + 1);
        all.add(primary);
        all.addAll(fallbacks);
        return List.copyOf(all);
    }

    public boolean hasFallback() { return !fallbacks.isEmpty(); }

    /** Primer respaldo o null. Conveniencia hasta que el gateway recorra la cadena entera. */
    public AiModelSpec fallback() { return fallbacks.isEmpty() ? null : fallbacks.get(0); }
}
