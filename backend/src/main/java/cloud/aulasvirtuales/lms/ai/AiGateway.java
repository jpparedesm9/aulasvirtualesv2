package cloud.aulasvirtuales.lms.ai;

/**
 * Interface: AiGateway
 *
 * Single entry point to the AI providers. Blocking: it honours the queue, fallbacks and the cache. Requires an institution context.
 *
 * *Do not call {@link #chat} or {@link #embed} inside an open transaction* (they throw {@link IllegalStateException}).
 * The capacity lease takes its own pool connection for a short transaction on acquire and another on release; a caller
 * transaction would hold a second connection for the whole provider call (seconds), and with many threads in parallel
 * it would exhaust the pool. Read what you need, close the transaction, call the AI and open another one to save the result.
 */
public interface AiGateway {
    /**
     * Function: chat
     *
     * Sends a conversation to the model assigned to the request's slot.
     *
     * Throws:
     *
     *    IllegalStateException if a transaction is active on the thread.
     */
    ChatResponse chat(ChatRequest request);

    /**
     * Function: embed
     *
     * Computes the vectors of the texts with the model of the EMBEDDING slot.
     *
     * Throws:
     *
     *    IllegalStateException if a transaction is active on the thread.
     */
    EmbeddingResponse embed(EmbeddingRequest request);

    /**
     * Function: status
     *
     * Which slots are usable and which providers have credentials.
     */
    AiStatus status();
}
