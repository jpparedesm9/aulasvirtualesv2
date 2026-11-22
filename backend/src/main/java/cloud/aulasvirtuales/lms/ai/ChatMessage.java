package cloud.aulasvirtuales.lms.ai;

/**
 * Class: ChatMessage
 *
 * A chat message. {@code stable} = fixed part of the prompt (system, instructions) that the provider can cache as a prefix;
 * stable ones must come first.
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
