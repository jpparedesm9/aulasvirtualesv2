package cloud.aulasvirtuales.lms.auth;

import java.util.Optional;

/** Proveedores de inicio de sesión externo ({@code google}, {@code microsoft}) y sus credenciales de plataforma (API pública de `auth`). */
public interface SsoProviders {

    /** Id y secreto del cliente OAuth de la plataforma para un proveedor. {@link #toString()} nunca imprime el secreto. */
    record Credentials(String clientId, String clientSecret) {
        @Override
        public String toString() {
            return "Credentials[clientId=" + clientId + ", clientSecret=" + (clientSecret == null ? "null" : "***") + "]";
        }
    }

    /** {@code true} si el proveedor existe y tiene id y secreto guardados en los ajustes de la plataforma. */
    boolean configured(String provider);

    /** Las credenciales vigentes, o vacío si el proveedor es desconocido o le falta el id o el secreto. */
    Optional<Credentials> credentials(String provider);
}
