package cloud.aulasvirtuales.lms.ai;

import java.util.Map;

/**
 * Class: AiStatus
 *
 * Which slots have an active model whose provider has credentials, and which providers have credentials.
 */
public record AiStatus(boolean teacher, boolean student, boolean embedding, Map<AiProvider, Boolean> configured) {

    public AiStatus {
        configured = configured == null ? Map.of() : Map.copyOf(configured);
    }

    public AiStatus(boolean teacher, boolean student, boolean embedding) { this(teacher, student, embedding, Map.of()); }
}
