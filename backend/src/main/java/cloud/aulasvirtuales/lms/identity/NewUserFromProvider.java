package cloud.aulasvirtuales.lms.identity;

/**
 * Class: NewUserFromProvider
 *
 * Data of an account born from signing in with Google or Microsoft: no password, the username is generated from the email.
 *
 * Parameters:
 *
 *    email       - Email verified by the provider.
 *    displayName - Name; if missing the local part of the email is used.
 *    locale      - Language; null or not enabled = the institution's first language.
 */
public record NewUserFromProvider(String email, String displayName, String locale) { }
