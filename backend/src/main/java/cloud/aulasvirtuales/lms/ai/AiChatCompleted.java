package cloud.aulasvirtuales.lms.ai;

import java.util.UUID;

/**
 * Class: AiChatCompleted
 *
 * Event: a chat (TEACHER or STUDENT) was answered successfully by a provider (not from the cache). The billing module listens to it
 * to count the query.
 */
public record AiChatCompleted(UUID tenantId, AiSlot slot) { }
