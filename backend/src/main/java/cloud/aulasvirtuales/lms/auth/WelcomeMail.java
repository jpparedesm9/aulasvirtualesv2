package cloud.aulasvirtuales.lms.auth;

import java.util.UUID;

/**
 * Interface: WelcomeMail
 *
 * Welcome message for accounts created in bulk (bulk upload): the same email as the manual sign-up one, through the bulk lane.
 */
public interface WelcomeMail {
    /**
     * Function: sendBulk
     *
     * Generates for the account {@code userId} of the context's institution a new «create password» link, valid for
     * {@code app.auth.welcome-link-ttl} (7 days), which invalidates the previous ones; builds the welcome email in the account's language
     * and hands it to the bulk lane ({@code EmailSender.sendBulk}).
     *
     * The link is stored in its own transaction that commits *before* the email is delivered: a link that gets rolled back
     * never goes out by email, even if the caller's transaction is rolled back afterwards.
     *
     * Parameters:
     *
     *    userId - Account created in bulk.
     *
     * Returns:
     *
     *    {@code true} if the mail service accepted the email; {@code false}, without generating a link or sending anything, if the
     *    account does not exist in the institution or is not active.
     *
     * Throws:
     *
     *    RuntimeException the mail service's own if it does not accept it: not configured or no recipient, or {@code MailRejectedException}
     *    if the bulk lane does not admit it (full, institution quota exhausted or shutting down). The generated link stays stored but
     *    has not gone out.
     */
    boolean sendBulk(UUID userId);
}
