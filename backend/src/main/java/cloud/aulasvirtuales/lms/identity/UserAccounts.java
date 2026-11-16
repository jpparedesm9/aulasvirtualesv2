package cloud.aulasvirtuales.lms.identity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface UserAccounts {
    /** Valida la contraseña y calcula su hash dentro de la transacción de quien llama; en un camino concurrido, mejor la variante preparada. */
    UserAccount create(NewUser newUser);
    /** Como {@link #create(NewUser)} con la contraseña ya preparada: no calcula nada caro ({@code rawPassword} no se mira). */
    UserAccount create(NewUser newUser, PreparedPassword password);
    /**
     * Alta pública (membresía, cobros B): como {@link #create} (validación, unicidad, tope del plan) pero la cuenta nace PENDING y no
     * puede iniciar sesión hasta que se active (primera aprobación de PayPal o confirmación del correo).
     */
    UserAccount createPending(NewUser newUser);
    /** Como {@link #createPending(NewUser)} con la contraseña ya preparada: no calcula nada caro ({@code rawPassword} no se mira). */
    UserAccount createPending(NewUser newUser, PreparedPassword password);
    /**
     * Valida la contraseña con la política de la institución ({@code PASSWORD_POLICY} si no la cumple) y calcula su hash. El hash es
     * caro a propósito (Argon2: 16 MiB y decenas de milisegundos, con un tope de cálculos a la vez): llámese SIN transacción abierta,
     * antes de abrir la que guarda el resultado, para no retener una conexión del pool mientras se calcula o se espera turno.
     */
    PreparedPassword preparePassword(String rawPassword);
    /**
     * Alta sin contraseña (carga masiva): valida el formato del usuario, el correo, la unicidad y el idioma de la institución, pasa por
     * el tope del plan y crea la cuenta ACTIVE con {@code password_hash} nulo. No publica {@link UserCreated}: la bienvenida de la
     * carga sale por su propia cola. Quien llama pone la transacción: el bloqueo de plazas dura hasta su commit.
     */
    UserAccount createWithoutPassword(NewUserWithoutPassword newUser);
    /**
     * Alta al entrar con Google o Microsoft: cuenta ACTIVE sin contraseña, usuario generado del correo, tope del plan (sin cupo:
     * {@code PLAN_LIMIT_REACHED}). No publica {@link UserCreated}: no hay bienvenida con enlace de contraseña.
     */
    UserAccount createFromProvider(NewUserFromProvider newUser);
    /** Anota solo {@code last_login_at}: no toca el contador ni el bloqueo por contraseña. */
    void touchLastLogin(UUID userId);
    /** Borra la cuenta solo si sigue PENDING (alta abandonada). Bloquea la fila; {@code true} si la borró. */
    boolean deleteIfPending(UUID id);
    Optional<UserAccount> findByLogin(String emailOrUsername);
    /** Búsqueda solo por correo (sin distinguir mayúsculas) en la institución actual; no cae al usuario como {@link #findByLogin}. */
    Optional<UserAccount> findByEmail(String email);
    Optional<UserAccount> findById(UUID id);
    Page<UserAccount> list(Pageable pageable);
    List<UserAccount> findAllById(Collection<UUID> ids);
    /** Búsqueda por nombre, usuario o correo (sin distinguir mayúsculas) entre las cuentas no suspendidas. */
    Page<UserAccount> search(String query, Pageable pageable);
    /** Cuentas ACTIVE que nunca han iniciado sesión, con búsqueda opcional por nombre, usuario o correo. */
    Page<UserAccount> neverLoggedIn(String query, Pageable pageable);
    /** Ids de las cuentas cuyo nombre, usuario o correo contienen el texto (máx. {@code limit}). */
    List<UUID> searchIds(String query, int limit);
    /** Ids de todas las cuentas ACTIVE del tenant actual (audiencia de los avisos institucionales). */
    List<UUID> activeUserIds();
    /** Campos nulos = sin cambio; {@code nationalId} en blanco la borra. */
    UserAccount update(UUID id, String displayName, String locale, String timezone, UserAccount.UserStatusView status, String nationalId);
    boolean verifyPassword(UUID userId, String rawPassword);
    /** Guarda una contraseña ya preparada con {@link #preparePassword}; {@code NOT_FOUND} si la cuenta no existe. */
    void changePassword(UUID userId, PreparedPassword password);
    void recordFailure(UUID userId);
    void recordSuccess(UUID userId);
}
