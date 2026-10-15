package cloud.aulasvirtuales.lms.settings;

/**
 * Cifrado de datos sensibles de otros módulos (p. ej. el destino de un retiro) con la misma primitiva y la misma clave maestra
 * que los secretos de los ajustes ({@code SETTINGS_MASTER_KEY}, AES-256-GCM). El {@code context} se usa como dato autenticado:
 * un valor cifrado para un contexto no se abre con otro. No se inventa criptografía (spec cobros C §8).
 */
public interface SecretBox {

    /** {@code false} sin {@code SETTINGS_MASTER_KEY}: quien la use debe rechazar la operación antes de guardar nada. */
    boolean available();

    byte[] seal(String context, String plaintext);

    /** @throws IllegalStateException si el contexto o la clave no coinciden o el valor está alterado */
    String open(String context, byte[] sealed);
}
