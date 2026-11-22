package cloud.aulasvirtuales.lms.identity;

import java.util.UUID;

/**
 * Class: UserCreated
 *
 * Event: An institution administrator created the account {@code userId}. It is published after the sign-up is committed; with {@code sendWelcome}
 * the authentication module sends the welcome email with a link for the person to choose their password.
 */
public record UserCreated(UUID userId, boolean sendWelcome) { }
