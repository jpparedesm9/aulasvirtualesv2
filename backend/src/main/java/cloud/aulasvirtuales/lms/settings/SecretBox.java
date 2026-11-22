package cloud.aulasvirtuales.lms.settings;

/**
 * Interface: SecretBox
 *
 * Cifrado de datos sensibles de otros módulos (p. ej. el destino de un retiro) con la misma primitiva y la misma clave maestra
 * que los secretos de los ajustes ({@code SETTINGS_MASTER_KEY}, AES-256-GCM). El {@code context} se usa como dato autenticado:
 * un valor cifrado para un contexto no se abre con otro. No se inventa criptografía (spec cobros C §8).
 */
public interface SecretBox {

    /**
     * Function: available
     *
     * Returns:
     *
     *    {@code false} sin {@code SETTINGS_MASTER_KEY}: quien la use debe rechazar la operación antes de guardar nada.
     */
    boolean available();

    /**
     * Function: seal
     *
     * Parameters:
     *
     *    context   - Dato autenticado que ata el valor a su uso (no puede estar en blanco).
     *    plaintext - Texto a cifrar.
     *
     * Returns:
     *
     *    Nonce de 12 bytes seguido del texto cifrado y su etiqueta.
     *
     * Throws:
     *
     *    IllegalStateException si no hay clave maestra configurada.
     */
    byte[] seal(String context, String plaintext);

    /**
     * Function: open
     *
     * Parameters:
     *
     *    context - El mismo contexto con el que se cifró.
     *    sealed  - Valor devuelto por {@link #seal}.
     *
     * Returns:
     *
     *    El texto original.
     *
     * Throws:
     *
     *    IllegalStateException si el contexto o la clave no coinciden o el valor está alterado.
     */
    String open(String context, byte[] sealed);
}
