package cloud.aulasvirtuales.lms.auth;

import java.time.Duration;
import java.util.UUID;

/**
 * Interface: AccountConfirmations
 *
 * Enlace de un solo uso para confirmar el correo de una cuenta PENDING del alta pública (membresías gratuitas, spec cobros B §2).
 * Comparte tabla de tokens con la recuperación de contraseña, pero cada enlace solo sirve para lo suyo.
 */
public interface AccountConfirmations {
    /**
     * Function: sendConfirmation
     *
     * Envía tras el commit, a la cuenta PENDING {@code userId} de la institución del contexto, el correo «confirme su correo» con un
     * enlace a {@code /unirse/confirmar?token=…} válido {@code ttl}. Invalida los enlaces anteriores. Otra cuenta no recibe nada.
     *
     * Parameters:
     *
     *    userId - Cuenta PENDING a confirmar.
     *    ttl    - Vigencia del enlace.
     */
    void sendConfirmation(UUID userId, Duration ttl);
    /**
     * Function: consumeConfirmation
     *
     * Consume el enlace dentro de la transacción del llamador y devuelve la cuenta. 401 {@code TOKEN_INVALID} si no existe, caducó, ya se
     * usó o la cuenta ya no está PENDING (un enlace de recuperación de contraseña nunca confirma); el error deshace el consumo.
     *
     * Parameters:
     *
     *    rawToken - Token en claro tal como llegó en el enlace.
     *
     * Returns:
     *
     *    El identificador de la cuenta confirmada.
     *
     * Throws:
     *
     *    DomainException con {@code TOKEN_INVALID} (401) en los casos descritos arriba.
     */
    UUID consumeConfirmation(String rawToken);
}
