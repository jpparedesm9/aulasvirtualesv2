package cloud.aulasvirtuales.lms.auth;

import java.util.Optional;

/**
 * Interface: AuthMethod
 *
 * Método de autenticación enchufable (contraseña local, etc.). {@code AuthMethodRegistry} los prueba en orden y se queda con el primero
 * que reconozca la cuenta, de modo que un método nuevo se añade registrando otro bean.
 */
public interface AuthMethod {

    /**
     * Function: code
     *
     * Returns:
     *
     *    Código estable del método (el de la contraseña local es {@code local}).
     */
    String code();

    /**
     * Function: authenticate
     *
     * Vacío si este método no aplica al usuario (p.ej. cuenta OIDC). Lanza DomainException si aplica y falla.
     *
     * Parameters:
     *
     *    request - Credenciales presentadas.
     *
     * Returns:
     *
     *    El resultado de la autenticación, o vacío si el método no corresponde a la cuenta.
     *
     * Throws:
     *
     *    DomainException si el método aplica a la cuenta pero la autenticación falla.
     */
    Optional<AuthOutcome> authenticate(AuthRequest request);
}
