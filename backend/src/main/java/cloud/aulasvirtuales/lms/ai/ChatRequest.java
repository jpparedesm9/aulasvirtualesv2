package cloud.aulasvirtuales.lms.ai;

import java.time.Duration;
import java.util.List;

/**
 * Petición de chat. slot ∈ {TEACHER, STUDENT}. maxTokens/temperature null = los de la asignación. maxWait null = ai.queue.max_wait_ms;
 * Duration.ZERO = solo si hay cupo ahora; un trabajo en segundo plano pasa un maxWait largo. cacheable solo surte efecto con temperature 0.
 */
public record ChatRequest(AiSlot slot, List<ChatMessage> messages, Integer maxTokens, Double temperature, boolean json, boolean cacheable,
                          Duration maxWait) {
    public ChatRequest {
        if (slot == null || !slot.isChat()) throw new IllegalArgumentException("slot de chat requerido (TEACHER o STUDENT)");
        if (messages == null || messages.isEmpty()) throw new IllegalArgumentException("messages vacío");
        if (maxWait != null && maxWait.isNegative()) throw new IllegalArgumentException("maxWait negativo");
        messages = List.copyOf(messages);
    }

    public static ChatRequest of(AiSlot slot, List<ChatMessage> messages) { return new ChatRequest(slot, messages, null, null, false, false, null); }
}
