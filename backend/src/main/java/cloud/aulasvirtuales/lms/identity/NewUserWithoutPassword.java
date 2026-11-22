package cloud.aulasvirtuales.lms.identity;

/**
 * Class: NewUserWithoutPassword
 *
 * Data of an account born without a password (bulk upload): the person chooses it later with the welcome link.
 *
 * Parameters:
 *
 *    username    - Username ({@code [a-z0-9._-]}, 3 to 64 characters).
 *    email       - Email.
 *    displayName - Display name.
 *    locale      - Language; it must be enabled at the institution.
 *    nationalId  - National ID or document number; null or blank = not recorded.
 */
public record NewUserWithoutPassword(String username, String email, String displayName, String locale, String nationalId) {
    public NewUserWithoutPassword(String username, String email, String displayName, String locale) {
        this(username, email, displayName, locale, null);
    }
}
