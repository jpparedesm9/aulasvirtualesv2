package cloud.aulasvirtuales.lms.ai;

import java.time.Duration;
import java.util.List;

/**
 * Class: ChatRequest
 *
 * Petición de chat.
 *
 * Parameters:
 *
 *    slot        - TEACHER o STUDENT; EMBEDDING se rechaza.
 *    messages    - Mensajes de la conversación (no puede estar vacío).
 *    maxTokens   - {@code null} usa el de la asignación.
 *    temperature - {@code null} usa la de la asignación.
 *    json        - Pide respuesta en JSON.
 *    cacheable   - Solo surte efecto con temperature 0.
 *    maxWait     - {@code null} usa ai.queue.max_wait_ms; {@code Duration.ZERO} significa solo si hay cupo ahora; un trabajo en
 *                  segundo plano pasa un valor largo.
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
     * Petición con todos los valores por omisión: sin JSON, sin caché y con los parámetros de la asignación.
     */
    public static ChatRequest of(AiSlot slot, List<ChatMessage> messages) { return new ChatRequest(slot, messages, null, null, false, false, null); }
}
