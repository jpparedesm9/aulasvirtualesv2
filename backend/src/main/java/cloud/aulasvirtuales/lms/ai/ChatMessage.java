package cloud.aulasvirtuales.lms.ai;

/**
 * Class: ChatMessage
 *
 * Un mensaje del chat. {@code stable} = parte fija del prompt (system, instrucciones) que el proveedor puede cachear como prefijo;
 * los estables deben ir primero.
 */
public record ChatMessage(Role role, String content, boolean stable) {

    public enum Role { SYSTEM, USER, ASSISTANT }

    public ChatMessage {
        if (role == null) throw new IllegalArgumentException("role");
        if (content == null) content = "";
    }

    public static ChatMessage system(String content) { return new ChatMessage(Role.SYSTEM, content, false); }
    public static ChatMessage stableSystem(String content) { return new ChatMessage(Role.SYSTEM, content, true); }
    public static ChatMessage user(String content) { return new ChatMessage(Role.USER, content, false); }
    public static ChatMessage assistant(String content) { return new ChatMessage(Role.ASSISTANT, content, false); }
}
