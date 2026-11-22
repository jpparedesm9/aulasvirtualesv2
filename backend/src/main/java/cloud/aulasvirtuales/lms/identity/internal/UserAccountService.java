package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.NewUserFromProvider;
import cloud.aulasvirtuales.lms.identity.NewUserWithoutPassword;
import cloud.aulasvirtuales.lms.identity.PreparedPassword;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.identity.UserStatusChanged;
import cloud.aulasvirtuales.lms.identity.UsernameSuggester;
import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import cloud.aulasvirtuales.lms.identity.internal.domain.UserStatus;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import cloud.aulasvirtuales.lms.shared.security.PasswordPolicy;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Class: UserAccountService
 *
 * Implementación de {@link UserAccounts}. Detalles que no se ven en la interfaz: el hash de contraseña (Argon2, caro) nunca se calcula
 * dentro de una transacción larga: {@code preparePassword} y {@code verifyPassword} no abren ninguna y {@code recordFailure} /
 * {@code recordSuccess} delegan en {@link LoginAttemptService}, dueño de su propia transacción. Las altas piden plaza al plan justo antes de
 * insertar (el bloqueo dura hasta el commit) y la unicidad se garantiza además con los índices únicos, por si dos altas coinciden. Los
 * cambios de estado y las altas con bienvenida publican eventos tras el commit.
 */
@Service
@Transactional
public class UserAccountService implements UserAccounts {

    private static final java.util.regex.Pattern USERNAME_FORMAT = java.util.regex.Pattern.compile("^[a-z0-9._-]{3,64}$");
    private static final java.util.regex.Pattern EMAIL_FORMAT = java.util.regex.Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    /** Lo más largo que puede ser una dirección de correo (RFC 5321). */
    private static final int EMAIL_MAX = 254;

    private final AppUserRepository users;
    private final PasswordHasher hasher;
    private final PasswordPolicy policy;
    private final SecurityPolicies policies;
    private final LoginAttemptService attempts;
    private final ObjectProvider<UserSlotGuard> slotGuard;
    private final Messages messages;
    private final ApplicationEventPublisher events;

    public UserAccountService(AppUserRepository users, PasswordHasher hasher, PasswordPolicy policy,
                              SecurityPolicies policies, LoginAttemptService attempts, ObjectProvider<UserSlotGuard> slotGuard,
                              Messages messages, ApplicationEventPublisher events) {
        this.users = users;
        this.hasher = hasher;
        this.policy = policy;
        this.policies = policies;
        this.attempts = attempts;
        this.slotGuard = slotGuard;
        this.messages = messages;
        this.events = events;
    }

    /**
     * Class: Hashed
     *
     * Lo que devuelve {@link #preparePassword}. No es un record: el hash no debe salir en un {@code toString}.
     */
    private static final class Hashed implements PreparedPassword {
        private final String hash;

        Hashed(String hash) { this.hash = hash; }
    }

    private static String hashOf(PreparedPassword password) {
        if (password instanceof Hashed hashed) return hashed.hash;
        throw new IllegalArgumentException("Solo vale la contraseña que devuelve preparePassword");
    }

    /**
     * SUPPORTS: no abre transacción. El hash es caro a propósito (Argon2: 16 MiB y decenas de milisegundos) y tiene un tope de cálculos
     * a la vez; quien va a guardar el resultado llama aquí antes de abrir su transacción, para no retener una conexión del pool mientras
     * se calcula ni mientras se espera turno.
     */
    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public PreparedPassword preparePassword(String raw) {
        policy.validate(raw, policies.passwordRules());
        return new Hashed(hasher.hash(raw));
    }

    @Override
    public UserAccount create(NewUser n) { return create(n, UserStatus.ACTIVE, null); }

    @Override
    public UserAccount create(NewUser n, PreparedPassword password) { return create(n, UserStatus.ACTIVE, hashOf(password)); }

    @Override
    public UserAccount createPending(NewUser n) { return create(n, UserStatus.PENDING, null); }

    @Override
    public UserAccount createPending(NewUser n, PreparedPassword password) { return create(n, UserStatus.PENDING, hashOf(password)); }

    @Override
    public UserAccount createWithoutPassword(NewUserWithoutPassword n) {
        String username = n.username() == null ? "" : n.username().trim();
        String email = n.email() == null ? "" : n.email().trim();
        String displayName = n.displayName() == null ? "" : n.displayName().trim();
        if (!USERNAME_FORMAT.matcher(username).matches()) throw invalid("username", "error.username.invalid");
        // medir antes de evaluar la expresión: con una cadena hostil (p. ej. «x@.a.a.a…@») retrocede de forma cuadrática
        if (email.length() > EMAIL_MAX || !EMAIL_FORMAT.matcher(email).matches()) throw invalid("email", "validation.email");
        if (displayName.isEmpty()) throw invalid("displayName", "validation.required");
        if (n.locale() == null || !policies.supportedLocales().contains(n.locale())) throw invalid("locale", "error.locale.unsupported");
        if (users.existsByEmailIgnoreCase(email) || users.existsByUsername(username)) throw new DomainException(ErrorCode.CONFLICT);
        AppUser u = new AppUser(username, email, displayName, n.locale());
        u.setNationalId(normalizeNationalId(n.nationalId()));
        u.setStatus(UserStatus.ACTIVE);   // sin hash: no puede entrar hasta que elija su contraseña con el enlace de bienvenida
        slotGuard.ifAvailable(UserSlotGuard::requireSlot);
        try {
            return toView(users.saveAndFlush(u));
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
    }

    @Override
    public UserAccount createFromProvider(NewUserFromProvider n) {
        String email = n.email() == null ? "" : n.email().trim();
        if (email.length() > EMAIL_MAX || !EMAIL_FORMAT.matcher(email).matches()) throw invalid("email", "validation.email");
        String displayName = n.displayName() == null ? "" : n.displayName().trim();
        if (displayName.isEmpty()) displayName = email.substring(0, email.indexOf('@'));
        List<String> supported = policies.supportedLocales();
        String locale = n.locale() != null && supported.contains(n.locale()) ? n.locale() : supported.get(0);
        if (users.existsByEmailIgnoreCase(email)) throw new DomainException(ErrorCode.CONFLICT);
        AppUser u = new AppUser(UsernameSuggester.fromEmail(email), email, displayName, locale);
        u.setStatus(UserStatus.ACTIVE);   // sin hash: la contraseña, si la quiere, la crea con «¿Olvidaste tu contraseña?»
        slotGuard.ifAvailable(UserSlotGuard::requireSlot);
        try {
            return toView(users.saveAndFlush(u));
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
    }

    @Override
    public void touchLastLogin(UUID userId) {
        users.findById(userId).ifPresent(u -> u.touchLastLogin(Instant.now()));
    }

    @Override
    public boolean deleteIfPending(UUID id) {
        return users.findForUpdate(id).filter(u -> u.getStatus() == UserStatus.PENDING).map(u -> {
            users.delete(u);
            users.flush();   // las filas que cuelgan de app_user caen por ON DELETE CASCADE / SET NULL
            return true;
        }).orElse(false);
    }

    /**
     * Function: create
     *
     * {@code preparedHash} nulo: la contraseña viene en claro en {@code n} y se valida y se calcula aquí, dentro de la transacción.
     */
    private UserAccount create(NewUser n, UserStatus status, String preparedHash) {
        String username = n.username().trim().toLowerCase();
        String email = n.email().trim();
        if (!USERNAME_FORMAT.matcher(username).matches()) throw invalid("username", "error.username.invalid");
        if (email.length() > EMAIL_MAX || !EMAIL_FORMAT.matcher(email).matches()) throw invalid("email", "validation.email");
        if (users.existsByEmailIgnoreCase(email) || users.existsByUsername(username)) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        String hash = preparedHash;
        if (hash == null) {
            policy.validate(n.rawPassword(), policies.passwordRules());
            hash = hasher.hash(n.rawPassword());
        }
        AppUser u = new AppUser(username, email, n.displayName().trim(), n.locale());
        u.setPasswordHash(hash);
        u.setStatus(status);
        // tope del plan (spec cobros A §8): toma el bloqueo por institución hasta el commit, así que va después del hash (caro), justo antes de insertar
        slotGuard.ifAvailable(UserSlotGuard::requireSlot);
        try {
            return toView(users.saveAndFlush(u));
        } catch (DataIntegrityViolationException e) {
            // Duplicado concurrente que pasó los pre-chequeos: lo atrapa el índice único.
            throw new DomainException(ErrorCode.CONFLICT);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserAccount> findByLogin(String emailOrUsername) {
        String v = emailOrUsername.trim();
        Optional<AppUser> byEmail = v.contains("@") ? users.findByEmailIgnoreCase(v) : Optional.empty();
        return byEmail.or(() -> users.findByUsername(v.toLowerCase())).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserAccount> findByEmail(String email) {
        return email == null ? Optional.empty() : users.findByEmailIgnoreCase(email.trim()).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserAccount> findById(UUID id) {
        return users.findById(id).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<UserAccount> list(Pageable pageable) {
        Pageable effective = pageable.getSort().isUnsorted()
                ? PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("username"))
                : pageable;
        return users.findAll(effective).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserAccount> findAllById(Collection<UUID> ids) {
        return ids.isEmpty() ? List.of() : users.findAllById(ids).stream().map(this::toView).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Page<UserAccount> search(String query, Pageable pageable) {
        return users.search(likePattern(query), pageable).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<UserAccount> neverLoggedIn(String query, Pageable pageable) {
        return users.searchNeverLoggedIn(likePattern(query), pageable).map(this::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> searchIds(String query, int limit) {
        return users.searchIds(likePattern(query), PageRequest.of(0, Math.max(1, limit)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> activeUserIds() { return users.activeIds(); }

    private static String likePattern(String query) {
        String q = query == null ? "" : query.trim().toLowerCase();
        return "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    @Override
    public UserAccount update(UUID id, String displayName, String locale, String timezone, UserAccount.UserStatusView status,
                              String nationalId) {
        AppUser u = users.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (displayName != null) u.setDisplayName(displayName.trim());
        if (locale != null) {
            // solo los idiomas que la institución tiene habilitados (el selector ya no ofrece otros)
            if (!policies.supportedLocales().contains(locale)) throw invalid("locale", "error.locale.unsupported");
            u.setLocale(locale);
        }
        if (timezone != null) u.setTimezone(normalizeTimezone(timezone));
        if (nationalId != null) u.setNationalId(normalizeNationalId(nationalId));
        // Toda salida de SUSPENDED (a ACTIVE o a PENDING) vuelve a ocupar plaza; PENDING -> ACTIVE no, porque PENDING ya cuenta (spec §8).
        if (u.getStatus() == UserStatus.SUSPENDED && status != null && status != UserAccount.UserStatusView.SUSPENDED) {
            slotGuard.ifAvailable(UserSlotGuard::requireSlot);
        }
        UserAccount.UserStatusView from = UserAccount.UserStatusView.valueOf(u.getStatus().name());
        if (status != null) u.setStatus(UserStatus.valueOf(status.name()));
        if (status != null && status != from) publishAfterCommit(new UserStatusChanged(u.getTenantId(), id, from, status));
        return toView(u);
    }

    /**
     * Function: publishAfterCommit
     *
     * Tras el commit de quien llama (los oyentes leen lo confirmado); sin transacción activa, al instante.
     */
    private void publishAfterCommit(UserStatusChanged event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            events.publishEvent(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { events.publishEvent(event); }
        });
    }

    /**
     * Function: verifyPassword
     *
     * NOT_SUPPORTED: el hash es caro a propósito (Argon2: 16 MiB y decenas de milisegundos) y se calcula sin transacción, para no retener
     * una conexión del pool mientras dura (un aula entrando a la vez lo vaciaba). La lectura y el re-hash van cada uno en la transacción
     * corta del repositorio.
     */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean verifyPassword(UUID userId, String raw) {
        String stored = users.findById(userId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)).getPasswordHash();
        if (stored == null) return false;   // cuenta sin contraseña (carga masiva): nada con qué comparar
        if (!hasher.matches(raw, stored)) return false;
        if (hasher.needsRehash(stored)) users.replacePasswordHash(userId, stored, hasher.hash(raw), Instant.now());
        return true;
    }

    @Override
    public void changePassword(UUID userId, PreparedPassword password) {
        AppUser u = users.findById(userId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        u.setPasswordHash(hashOf(password));
    }

    /** NOT_SUPPORTED: LoginAttemptService es dueño de la única transacción (evita dos conexiones por login). */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void recordFailure(UUID userId) { attempts.failure(userId); }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void recordSuccess(UUID userId) { attempts.success(userId); }

    /**
     * Function: normalizeTimezone
     *
     * En blanco ⇒ {@code UTC}, que es también el valor por defecto de la columna: «sin zona fijada» (así vacía el formulario la zona y
     * el calendario sigue avisando). Elegir UTC a propósito se guarda como {@code Etc/UTC}, la misma zona pero ya fijada, para que el
     * aviso desaparezca. Lo que no es una zona IANA (p. ej. {@code GMT+5} o {@code Z}) ⇒ 422 con el error en el campo.
     */
    private String normalizeTimezone(String timezone) {
        String tz = timezone.strip();
        if (tz.isEmpty()) return "UTC";
        if ("UTC".equals(tz)) return "Etc/UTC";
        if (!ZoneId.getAvailableZoneIds().contains(tz)) throw invalid("timezone", "error.timezone.invalid");
        return tz;
    }

    /**
     * Function: invalid
     *
     * 422 con el error en su campo: el formulario lo pinta bajo el campo y no como error general.
     */
    private DomainException invalid(String field, String messageKey) {
        return new DomainException(ErrorCode.VALIDATION)
                .withProperty("errors", List.of(Map.of("field", field, "message", messages.get(messageKey))));
    }

    private static final int NATIONAL_ID_MAX = 30;

    private DomainException tooLongNationalId() { return invalid("nationalId", "error.national-id.too-long"); }

    /**
     * Function: normalizeNationalId
     *
     * Recortada; en blanco = sin cédula ({@code null}); más de 30 caracteres es un error de validación.
     */
    private String normalizeNationalId(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.length() > NATIONAL_ID_MAX) throw tooLongNationalId();
        return v.isEmpty() ? null : v;
    }

    private UserAccount toView(AppUser u) {
        return new UserAccount(u.getId(), u.getTenantId(), u.getUsername(), u.getEmail(), u.getDisplayName(),
                UserAccount.UserStatusView.valueOf(u.getStatus().name()), u.getLocale(), u.getTimezone(),
                u.getAuthMethod(), u.isLocked(Instant.now()), u.getLastLoginAt(), u.getPasswordHash() != null, u.getNationalId());
    }
}
