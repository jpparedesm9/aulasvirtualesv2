package cloud.aulasvirtuales.lms.auth;

import java.time.Duration;
import java.util.UUID;

/** Enlace de un solo uso para confirmar el correo de una cuenta PENDING del alta pública (membresías gratuitas, spec cobros B §2). */
public interface AccountConfirmations {
    /**
     * Envía tras el commit, a la cuenta PENDING {@code userId} de la institución del contexto, el correo «confirme su correo» con un
     * enlace a {@code /unirse/confirmar?token=…} válido {@code ttl}. Invalida los enlaces anteriores. Otra cuenta no recibe nada.
     */
    void sendConfirmation(UUID userId, Duration ttl);
    /**
     * Consume el enlace dentro de la transacción del llamador y devuelve la cuenta. 401 {@code TOKEN_INVALID} si no existe, caducó, ya se
     * usó o la cuenta ya no está PENDING (un enlace de recuperación de contraseña nunca confirma); el error deshace el consumo.
     */
    UUID consumeConfirmation(String rawToken);
}
