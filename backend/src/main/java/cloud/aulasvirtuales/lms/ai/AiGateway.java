package cloud.aulasvirtuales.lms.ai;

/**
 * Interface: AiGateway
 *
 * Única puerta hacia los proveedores de IA. Bloquea: respeta cola, respaldo y caché. Requiere contexto de institución.
 *
 * *No llamar a {@link #chat} ni a {@link #embed} dentro de una transacción abierta* (lanzan {@link IllegalStateException}).
 * El lease de cupo toma su propia conexión del pool para una transacción corta al adquirir y otra al liberar; una transacción
 * del llamador retendría una segunda conexión durante toda la llamada al proveedor (segundos), y con muchos hilos en paralelo
 * agotaría el pool. Lee lo que necesites, cierra la transacción, llama a la IA y abre otra para guardar el resultado.
 */
public interface AiGateway {
    /**
     * Function: chat
     *
     * Envía una conversación al modelo asignado a la sección de la petición.
     *
     * Throws:
     *
     *    IllegalStateException si hay una transacción activa en el hilo.
     */
    ChatResponse chat(ChatRequest request);

    /**
     * Function: embed
     *
     * Calcula los vectores de los textos con el modelo de la sección EMBEDDING.
     *
     * Throws:
     *
     *    IllegalStateException si hay una transacción activa en el hilo.
     */
    EmbeddingResponse embed(EmbeddingRequest request);

    /**
     * Function: status
     *
     * Qué secciones están utilizables y qué proveedores tienen credenciales.
     */
    AiStatus status();
}
