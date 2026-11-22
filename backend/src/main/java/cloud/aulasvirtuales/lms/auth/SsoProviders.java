package cloud.aulasvirtuales.lms.auth;

import java.util.Optional;

/**
 * Interface: SsoProviders
 *
 * Proveedores de inicio de sesión externo ({@code google}, {@code microsoft}) y sus credenciales de plataforma (API pública de {@code auth}).
 */
public interface SsoProviders {

    /**
     * Class: Credentials
     *
     * Id y secreto del cliente OAuth de la plataforma para un proveedor. {@link #toString()} nunca imprime el secreto.
     *
     * Parameters:
     *
     *    clientId     - Id del cliente OAuth.
     *    clientSecret - Secreto del cliente.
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
     *    provider - Código del proveedor ({@code google} o {@code microsoft}).
     *
     * Returns:
     *
     *    {@code true} si el proveedor existe y tiene id y secreto guardados en los ajustes de la plataforma.
     */
    boolean configured(String provider);

    /**
     * Function: credentials
     *
     * Parameters:
     *
     *    provider - Código del proveedor.
     *
     * Returns:
     *
     *    Las credenciales vigentes, o vacío si el proveedor es desconocido o le falta el id o el secreto.
     */
    Optional<Credentials> credentials(String provider);
}
