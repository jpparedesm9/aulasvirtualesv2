package cloud.aulasvirtuales.lms.ai;

import java.time.Duration;
import java.util.List;

/**
 * Class: ChatRequest
 *
 * Chat request.
 *
 * Parameters:
 *
 *    slot        - TEACHER or STUDENT; EMBEDDING is rejected.
 *    messages    - Messages of the conversation (cannot be empty).
 *    maxTokens   - {@code null} uses the one from the assignment.
 *    temperature - {@code null} uses the one from the assignment.
 *    json        - Asks for a JSON response.
 *    cacheable   - Only takes effect with temperature 0.
 *    maxWait     - {@code null} uses ai.queue.max_wait_ms; {@code Duration.ZERO} means only if there is capacity right now; a
 *                  background job passes a long value.
 */
public record ChatRequest(AiSlot slot, List<ChatMessage> messages, Integer maxTokens, Double temperature, boolean json, boolean cacheable,
                          Duration maxWait) {
    public ChatRequest {
        if (slot == null || !slot.isChat()) throw new IllegalArgumentException("slot de chat requerido (TEACHER o STUDENT)");
        if (messages == null || messages.isEmpty()) throw new IllegalArgumentException("messages vacío");
        if (maxWait != null && maxWait.isNegative()) throw new IllegalArgumentException("maxWait negativo");
        messages = List.copyOf(messages);
    }

    /**
     * Function: of
     *
     * Request with every default value: no JSON, no cache and with the assignment's parameters.
     */
    public static ChatRequest of(AiSlot slot, List<ChatMessage> messages) { return new ChatRequest(slot, messages, null, null, false, false, null); }
}
