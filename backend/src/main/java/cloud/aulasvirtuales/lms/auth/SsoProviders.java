package cloud.aulasvirtuales.lms.auth;

import java.util.Optional;

/**
 * Interface: SsoProviders
 *
 * External sign-in providers ({@code google}, {@code microsoft}) and their platform credentials (public API of {@code auth}).
 */
public interface SsoProviders {

    /**
     * Class: Credentials
     *
     * Id and secret of the platform's OAuth client for a provider. {@link #toString()} never prints the secret.
     *
     * Parameters:
     *
     *    clientId     - OAuth client id.
     *    clientSecret - Client secret.
     */
    record Credentials(String clientId, String clientSecret) {
        @Override
        public String toString() {
            return "Credentials[clientId=" + clientId + ", clientSecret=" + (clientSecret == null ? "null" : "***") + "]";
        }
    }

    /**
     * Function: configured
     *
     * Parameters:
     *
     *    provider - Provider code ({@code google} or {@code microsoft}).
     *
     * Returns:
     *
     *    {@code true} if the provider exists and has an id and secret stored in the platform settings.
     */
    boolean configured(String provider);

    /**
     * Function: credentials
     *
     * Parameters:
     *
     *    provider - Provider code.
     *
     * Returns:
     *
     *    The current credentials, or empty if the provider is unknown or lacks the id or the secret.
     */
    Optional<Credentials> credentials(String provider);
}
