package cloud.aulasvirtuales.lms.auth;

/**
 * Class: AuthRequest
 *
 * Credentials presented at sign-in.
 *
 * Parameters:
 *
 *    login    - Username or email.
 *    password - Password in the clear.
 */
public record AuthRequest(String login, String password) { }
