package cloud.aulasvirtuales.lms.identity;

/**
 * Class: NewUser
 *
 * Data of a new account with a password. The username is stored lowercased and trimmed, and the email trimmed.
 *
 * Parameters:
 *
 *    username    - Username.
 *    email       - Email.
 *    displayName - Display name.
 *    rawPassword - Password in the clear; it is not looked at if a {@link PreparedPassword} is supplied.
 *    locale      - Account language.
 */
public record NewUser(String username, String email, String displayName, String rawPassword, String locale) { }
