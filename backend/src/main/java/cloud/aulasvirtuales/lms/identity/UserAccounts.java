package cloud.aulasvirtuales.lms.identity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * Interface: UserAccounts
 *
 * API pública del módulo de identidad: cuentas de usuario de la institución del {@code TenantContext} actual. Las cuentas están
 * aisladas por institución (RLS); el correo y el nombre de usuario son únicos dentro de cada una. Estados: PENDING (alta pública sin
 * confirmar; no puede iniciar sesión), ACTIVE y SUSPENDED. Las altas respetan el tope de usuarios del plan mediante
 * {@link UserSlotGuard} y toman el bloqueo de plazas hasta el commit del llamador. Las rutas de alta con contraseña tienen una variante
 * "preparada" ({@link #preparePassword(String)}) para no calcular el hash Argon2, caro a propósito, dentro de una transacción.
 */
public interface UserAccounts {

    /**
     * Function: create
     *
     * Valida la contraseña y calcula su hash dentro de la transacción de quien llama; en un camino concurrido, mejor la variante preparada.
     *
     * Parameters:
     *
     *    newUser - Datos de la cuenta, con la contraseña en claro.
     *
     * Returns:
     *
     *    La cuenta ACTIVE creada.
     *
     * Throws:
     *
     *    DomainException con {@code CONFLICT} si el correo o el usuario ya existen, {@code PASSWORD_POLICY} si la contraseña incumple la
     *    política de la institución o {@code PLAN_LIMIT_REACHED} si no caben más usuarios.
     */
    UserAccount create(NewUser newUser);

    /**
     * Function: create
     *
     * Como {@link #create(NewUser)} con la contraseña ya preparada: no calcula nada caro ({@code rawPassword} no se mira).
     *
     * Parameters:
     *
     *    newUser  - Datos de la cuenta.
     *    password - Contraseña obtenida con {@link #preparePassword(String)}.
     *
     * Returns:
     *
     *    La cuenta ACTIVE creada.
     */
    UserAccount create(NewUser newUser, PreparedPassword password);

    /**
     * Function: createPending
     *
     * Alta pública (membresía, cobros B): como {@link #create} (validación, unicidad, tope del plan) pero la cuenta nace PENDING y no
     * puede iniciar sesión hasta que se active (primera aprobación de PayPal o confirmación del correo).
     *
     * Parameters:
     *
     *    newUser - Datos de la cuenta, con la contraseña en claro.
     *
     * Returns:
     *
     *    La cuenta PENDING creada.
     */
    UserAccount createPending(NewUser newUser);

    /**
     * Function: createPending
     *
     * Como {@link #createPending(NewUser)} con la contraseña ya preparada: no calcula nada caro ({@code rawPassword} no se mira).
     *
     * Parameters:
     *
     *    newUser  - Datos de la cuenta.
     *    password - Contraseña obtenida con {@link #preparePassword(String)}.
     *
     * Returns:
     *
     *    La cuenta PENDING creada.
     */
    UserAccount createPending(NewUser newUser, PreparedPassword password);

    /**
     * Function: preparePassword
     *
     * Valida la contraseña con la política de la institución ({@code PASSWORD_POLICY} si no la cumple) y calcula su hash. El hash es
     * caro a propósito (Argon2: 16 MiB y decenas de milisegundos, con un tope de cálculos a la vez): llámese SIN transacción abierta,
     * antes de abrir la que guarda el resultado, para no retener una conexión del pool mientras se calcula o se espera turno.
     *
     * Parameters:
     *
     *    rawPassword - Contraseña en claro.
     *
     * Returns:
     *
     *    La contraseña lista para entregar a {@code create}, {@code createPending} o {@link #changePassword}.
     *
     * Throws:
     *
     *    DomainException con {@code PASSWORD_POLICY} si no cumple la política.
     */
    PreparedPassword preparePassword(String rawPassword);

    /**
     * Function: createWithoutPassword
     *
     * Alta sin contraseña (carga masiva): valida el formato del usuario, el correo, la unicidad y el idioma de la institución, pasa por
     * el tope del plan y crea la cuenta ACTIVE con {@code password_hash} nulo. No publica {@link UserCreated}: la bienvenida de la
     * carga sale por su propia cola. Quien llama pone la transacción: el bloqueo de plazas dura hasta su commit.
     *
     * Parameters:
     *
     *    newUser - Datos de la cuenta.
     *
     * Returns:
     *
     *    La cuenta ACTIVE creada.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} (error en el campo) si el usuario, el correo, el nombre o el idioma no son válidos,
     *    {@code CONFLICT} si el correo o el usuario ya existen, o {@code PLAN_LIMIT_REACHED}.
     */
    UserAccount createWithoutPassword(NewUserWithoutPassword newUser);

    /**
     * Function: createFromProvider
     *
     * Alta al entrar con Google o Microsoft: cuenta ACTIVE sin contraseña, usuario generado del correo, tope del plan (sin cupo:
     * {@code PLAN_LIMIT_REACHED}). No publica {@link UserCreated}: no hay bienvenida con enlace de contraseña.
     *
     * Parameters:
     *
     *    newUser - Correo, nombre e idioma de la identidad verificada.
     *
     * Returns:
     *
     *    La cuenta ACTIVE creada.
     *
     * Throws:
     *
     *    DomainException con {@code CONFLICT} si el correo ya existe, o {@code PLAN_LIMIT_REACHED} si no hay cupo.
     */
    UserAccount createFromProvider(NewUserFromProvider newUser);

    /**
     * Function: touchLastLogin
     *
     * Anota solo {@code last_login_at}: no toca el contador ni el bloqueo por contraseña.
     *
     * Parameters:
     *
     *    userId - Cuenta que entró.
     */
    void touchLastLogin(UUID userId);

    /**
     * Function: deleteIfPending
     *
     * Borra la cuenta solo si sigue PENDING (alta abandonada). Bloquea la fila; {@code true} si la borró.
     *
     * Parameters:
     *
     *    id - Cuenta a borrar.
     *
     * Returns:
     *
     *    true si la cuenta estaba PENDING y se borró.
     */
    boolean deleteIfPending(UUID id);

    /**
     * Function: findByLogin
     *
     * Parameters:
     *
     *    emailOrUsername - Lo que la persona escribió al entrar. Con una arroba se busca primero por correo y, si no hay, por usuario.
     *
     * Returns:
     *
     *    La cuenta, o vacío.
     */
    Optional<UserAccount> findByLogin(String emailOrUsername);

    /**
     * Function: findByEmail
     *
     * Búsqueda solo por correo (sin distinguir mayúsculas) en la institución actual; no cae al usuario como {@link #findByLogin}.
     *
     * Parameters:
     *
     *    email - Correo.
     *
     * Returns:
     *
     *    La cuenta, o vacío (también si el correo es null).
     */
    Optional<UserAccount> findByEmail(String email);

    /**
     * Function: findById
     *
     * Parameters:
     *
     *    id - Identificador de la cuenta.
     *
     * Returns:
     *
     *    La cuenta, o vacío si no existe en la institución actual.
     */
    Optional<UserAccount> findById(UUID id);

    /**
     * Function: list
     *
     * Parameters:
     *
     *    pageable - Página; sin orden se ordena por nombre de usuario.
     *
     * Returns:
     *
     *    Las cuentas de la institución.
     */
    Page<UserAccount> list(Pageable pageable);

    /**
     * Function: findAllById
     *
     * Parameters:
     *
     *    ids - Identificadores.
     *
     * Returns:
     *
     *    Las cuentas que existen entre ellos (lista vacía si {@code ids} está vacío).
     */
    List<UserAccount> findAllById(Collection<UUID> ids);

    /**
     * Function: search
     *
     * Búsqueda por nombre, usuario o correo (sin distinguir mayúsculas) entre las cuentas no suspendidas.
     *
     * Parameters:
     *
     *    query    - Texto a buscar; los comodines se tratan como texto literal.
     *    pageable - Página.
     *
     * Returns:
     *
     *    Las cuentas coincidentes.
     */
    Page<UserAccount> search(String query, Pageable pageable);

    /**
     * Function: neverLoggedIn
     *
     * Cuentas ACTIVE que nunca han iniciado sesión, con búsqueda opcional por nombre, usuario o correo.
     *
     * Parameters:
     *
     *    query    - Texto a buscar.
     *    pageable - Página.
     *
     * Returns:
     *
     *    Las cuentas coincidentes.
     */
    Page<UserAccount> neverLoggedIn(String query, Pageable pageable);

    /**
     * Function: searchIds
     *
     * Ids de las cuentas cuyo nombre, usuario o correo contienen el texto (máx. {@code limit}).
     *
     * Parameters:
     *
     *    query - Texto a buscar.
     *    limit - Máximo de resultados (al menos 1).
     *
     * Returns:
     *
     *    Los identificadores.
     */
    List<UUID> searchIds(String query, int limit);

    /**
     * Function: activeUserIds
     *
     * Returns:
     *
     *    Ids de todas las cuentas ACTIVE del tenant actual (audiencia de los avisos institucionales).
     */
    List<UUID> activeUserIds();

    /**
     * Function: update
     *
     * Campos nulos = sin cambio; {@code nationalId} en blanco la borra. Salir de SUSPENDED vuelve a ocupar una plaza del plan. Si el
     * estado cambia publica {@link UserStatusChanged} tras el commit.
     *
     * Parameters:
     *
     *    id          - Cuenta.
     *    displayName - Nombre visible.
     *    locale      - Idioma; debe ser uno de los habilitados en la institución.
     *    timezone    - Zona IANA; en blanco la deja "sin fijar" (UTC) y UTC explícito se guarda como {@code Etc/UTC}.
     *    status      - Estado.
     *    nationalId  - Cédula o documento (hasta 30 caracteres).
     *
     * Returns:
     *
     *    La cuenta actualizada.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND}, {@code VALIDATION} (error en el campo) o {@code PLAN_LIMIT_REACHED}.
     */
    UserAccount update(UUID id, String displayName, String locale, String timezone, UserAccount.UserStatusView status, String nationalId);

    /**
     * Function: verifyPassword
     *
     * Comprueba la contraseña y, si el hash guardado es de un algoritmo antiguo, lo reemplaza por uno Argon2. No cuenta el intento
     * (para eso están {@link #recordFailure} y {@link #recordSuccess}).
     *
     * Parameters:
     *
     *    userId      - Cuenta.
     *    rawPassword - Contraseña en claro.
     *
     * Returns:
     *
     *    true si coincide; false si no, o si la cuenta no tiene contraseña.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si la cuenta no existe.
     */
    boolean verifyPassword(UUID userId, String rawPassword);

    /**
     * Function: changePassword
     *
     * Guarda una contraseña ya preparada con {@link #preparePassword}; {@code NOT_FOUND} si la cuenta no existe.
     *
     * Parameters:
     *
     *    userId   - Cuenta.
     *    password - Contraseña preparada.
     */
    void changePassword(UUID userId, PreparedPassword password);

    /**
     * Function: recordFailure
     *
     * Cuenta un intento fallido de contraseña, en su propia transacción; al llegar al umbral de la política de bloqueo de la
     * institución la cuenta queda bloqueada un tiempo.
     *
     * Parameters:
     *
     *    userId - Cuenta.
     */
    void recordFailure(UUID userId);

    /**
     * Function: recordSuccess
     *
     * Registra un ingreso correcto con contraseña (limpia el contador de fallos), en su propia transacción.
     *
     * Parameters:
     *
     *    userId - Cuenta.
     */
    void recordSuccess(UUID userId);
}
