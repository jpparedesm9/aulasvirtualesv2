package cloud.aulasvirtuales.lms.ai;

/** Única puerta hacia los proveedores de IA. Bloquea: respeta cola, respaldo y caché. Requiere contexto de institución. */
public interface AiGateway {
    ChatResponse chat(ChatRequest request);
    EmbeddingResponse embed(EmbeddingRequest request);
    AiStatus status();
}
