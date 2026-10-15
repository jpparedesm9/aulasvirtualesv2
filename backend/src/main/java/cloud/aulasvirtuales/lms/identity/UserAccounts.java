package cloud.aulasvirtuales.lms.identity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface UserAccounts {
    UserAccount create(NewUser newUser);
    /**
     * Alta pública (membresía, cobros B): como {@link #create} (validación, unicidad, tope del plan) pero la cuenta nace PENDING y no
     * puede iniciar sesión hasta que se active (primera aprobación de PayPal o confirmación del correo).
     */
    UserAccount createPending(NewUser newUser);
    /** Borra la cuenta solo si sigue PENDING (alta abandonada). Bloquea la fila; {@code true} si la borró. */
    boolean deleteIfPending(UUID id);
    Optional<UserAccount> findByLogin(String emailOrUsername);
    Optional<UserAccount> findById(UUID id);
    Page<UserAccount> list(Pageable pageable);
    List<UserAccount> findAllById(Collection<UUID> ids);
    /** Búsqueda por nombre, usuario o correo (sin distinguir mayúsculas) entre las cuentas no suspendidas. */
    Page<UserAccount> search(String query, Pageable pageable);
    /** Ids de las cuentas cuyo nombre, usuario o correo contienen el texto (máx. {@code limit}). */
    List<UUID> searchIds(String query, int limit);
    /** Ids de todas las cuentas ACTIVE del tenant actual (audiencia de los avisos institucionales). */
    List<UUID> activeUserIds();
    UserAccount update(UUID id, String displayName, String locale, String timezone, UserAccount.UserStatusView status);
    boolean verifyPassword(UUID userId, String rawPassword);
    void changePassword(UUID userId, String rawPassword);
    void recordFailure(UUID userId);
    void recordSuccess(UUID userId);
}
