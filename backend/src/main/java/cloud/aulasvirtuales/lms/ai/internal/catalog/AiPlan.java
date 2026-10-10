package cloud.aulasvirtuales.lms.ai.internal.catalog;

import cloud.aulasvirtuales.lms.ai.AiSlot;

/** Lo que el gateway necesita para una sección: primario, respaldo opcional y parámetros por defecto. */
public record AiPlan(AiSlot slot, AiModelSpec primary, AiModelSpec fallback, double temperature, Integer maxTokens) {
    public boolean hasFallback() { return fallback != null; }
}
