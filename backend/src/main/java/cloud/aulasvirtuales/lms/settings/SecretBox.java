package cloud.aulasvirtuales.lms.settings;

/**
 * Interface: SecretBox
 *
 * Encryption of sensitive data of other modules (e.g. a withdrawal's destination) with the same primitive and the same master key
 * as the settings secrets ({@code SETTINGS_MASTER_KEY}, AES-256-GCM). The {@code context} is used as authenticated data:
 * a value encrypted for one context does not open with another. No cryptography is invented (payments spec C §8).
 */
public interface SecretBox {

    /**
     * Function: available
     *
     * Returns:
     *
     *    {@code false} without {@code SETTINGS_MASTER_KEY}: whoever uses it must reject the operation before storing anything.
     */
    boolean available();

    /**
     * Function: seal
     *
     * Parameters:
     *
     *    context   - Authenticated data that ties the value to its use (cannot be blank).
     *    plaintext - Text to encrypt.
     *
     * Returns:
     *
     *    12-byte nonce followed by the ciphertext and its tag.
     *
     * Throws:
     *
     *    IllegalStateException if no master key is configured.
     */
    byte[] seal(String context, String plaintext);

    /**
     * Function: open
     *
     * Parameters:
     *
     *    context - The same context it was encrypted with.
     *    sealed  - Value returned by {@link #seal}.
     *
     * Returns:
     *
     *    The original text.
     *
     * Throws:
     *
     *    IllegalStateException if the context or the key do not match or the value has been tampered with.
     */
    String open(String context, byte[] sealed);
}
