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
 * Public API of the identity module: user accounts of the institution in the current {@code TenantContext}. Accounts are
 * isolated per institution (RLS); the email and the username are unique within each one. States: PENDING (unconfirmed public
 * sign-up; cannot sign in), ACTIVE and SUSPENDED. Sign-ups respect the plan's user cap through
 * {@link UserSlotGuard} and hold the seat lock until the caller commits. The password sign-up routes have a "prepared" variant
 * ({@link #preparePassword(String)}) so as not to compute the Argon2 hash, expensive on purpose, inside a transaction.
 */
public interface UserAccounts {

    /**
     * Function: create
     *
     * Validates the password and computes its hash inside the caller's transaction; on a busy path, the prepared variant is better.
     *
     * Parameters:
     *
     *    newUser - Account data, with the password in the clear.
     *
     * Returns:
     *
     *    The created ACTIVE account.
     *
     * Throws:
     *
     *    DomainException with {@code CONFLICT} if the email or the username already exist, {@code PASSWORD_POLICY} if the password breaks the
     *    institution's policy or {@code PLAN_LIMIT_REACHED} if no more users fit.
     */
    UserAccount create(NewUser newUser);

    /**
     * Function: create
     *
     * Like {@link #create(NewUser)} with the password already prepared: it computes nothing expensive ({@code rawPassword} is not looked at).
     *
     * Parameters:
     *
     *    newUser  - Account data.
     *    password - Password obtained with {@link #preparePassword(String)}.
     *
     * Returns:
     *
     *    The created ACTIVE account.
     */
    UserAccount create(NewUser newUser, PreparedPassword password);

    /**
     * Function: createPending
     *
     * Public sign-up (membership, payments B): like {@link #create} (validation, uniqueness, plan cap) but the account is born PENDING and cannot
     * sign in until it is activated (first PayPal approval or email confirmation).
     *
     * Parameters:
     *
     *    newUser - Account data, with the password in the clear.
     *
     * Returns:
     *
     *    The created PENDING account.
     */
    UserAccount createPending(NewUser newUser);

    /**
     * Function: createPending
     *
     * Like {@link #createPending(NewUser)} with the password already prepared: it computes nothing expensive ({@code rawPassword} is not looked at).
     *
     * Parameters:
     *
     *    newUser  - Account data.
     *    password - Password obtained with {@link #preparePassword(String)}.
     *
     * Returns:
     *
     *    The created PENDING account.
     */
    UserAccount createPending(NewUser newUser, PreparedPassword password);

    /**
     * Function: preparePassword
     *
     * Validates the password against the institution's policy ({@code PASSWORD_POLICY} if it does not comply) and computes its hash. The hash is
     * expensive on purpose (Argon2: 16 MiB and tens of milliseconds, with a cap on simultaneous computations): call it WITHOUT an open transaction,
     * before opening the one that stores the result, so as not to hold a pool connection while it is computed or while waiting for a turn.
     *
     * Parameters:
     *
     *    rawPassword - Password in the clear.
     *
     * Returns:
     *
     *    The password ready to hand to {@code create}, {@code createPending} or {@link #changePassword}.
     *
     * Throws:
     *
     *    DomainException with {@code PASSWORD_POLICY} if it does not comply with the policy.
     */
    PreparedPassword preparePassword(String rawPassword);

    /**
     * Function: createWithoutPassword
     *
     * Sign-up without a password (bulk upload): validates the username format, the email, the uniqueness and the institution's language, goes through
     * the plan cap and creates the ACTIVE account with a null {@code password_hash}. It does not publish {@link UserCreated}: the upload's
     * welcome goes out through its own queue. The caller supplies the transaction: the seat lock lasts until its commit.
     *
     * Parameters:
     *
     *    newUser - Account data.
     *
     * Returns:
     *
     *    The created ACTIVE account.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} (field error) if the username, email, name or language are not valid,
     *    {@code CONFLICT} if the email or the username already exist, or {@code PLAN_LIMIT_REACHED}.
     */
    UserAccount createWithoutPassword(NewUserWithoutPassword newUser);

    /**
     * Function: createFromProvider
     *
     * Sign-up when signing in with Google or Microsoft: ACTIVE account without a password, username generated from the email, plan cap (no room:
     * {@code PLAN_LIMIT_REACHED}). It does not publish {@link UserCreated}: there is no welcome with a password link.
     *
     * Parameters:
     *
     *    newUser - Email, name and language of the verified identity.
     *
     * Returns:
     *
     *    The created ACTIVE account.
     *
     * Throws:
     *
     *    DomainException with {@code CONFLICT} if the email already exists, or {@code PLAN_LIMIT_REACHED} if there is no room.
     */
    UserAccount createFromProvider(NewUserFromProvider newUser);

    /**
     * Function: touchLastLogin
     *
     * Records only {@code last_login_at}: it does not touch the counter or the password lockout.
     *
     * Parameters:
     *
     *    userId - Account that signed in.
     */
    void touchLastLogin(UUID userId);

    /**
     * Function: deleteIfPending
     *
     * Deletes the account only if it is still PENDING (abandoned sign-up). Locks the row; {@code true} if it deleted it.
     *
     * Parameters:
     *
     *    id - Account to delete.
     *
     * Returns:
     *
     *    true if the account was PENDING and was deleted.
     */
    boolean deleteIfPending(UUID id);

    /**
     * Function: findByLogin
     *
     * Parameters:
     *
     *    emailOrUsername - What the person typed when signing in. With an at sign, it looks first by email and, if none, by username.
     *
     * Returns:
     *
     *    The account, or empty.
     */
    Optional<UserAccount> findByLogin(String emailOrUsername);

    /**
     * Function: findByEmail
     *
     * Search by email only (case-insensitive) in the current institution; it does not fall back to the username like {@link #findByLogin}.
     *
     * Parameters:
     *
     *    email - Email.
     *
     * Returns:
     *
     *    The account, or empty (also if the email is null).
     */
    Optional<UserAccount> findByEmail(String email);

    /**
     * Function: findById
     *
     * Parameters:
     *
     *    id - Account identifier.
     *
     * Returns:
     *
     *    The account, or empty if it does not exist in the current institution.
     */
    Optional<UserAccount> findById(UUID id);

    /**
     * Function: list
     *
     * Parameters:
     *
     *    pageable - Page; with no sort it is ordered by username.
     *
     * Returns:
     *
     *    The institution's accounts.
     */
    Page<UserAccount> list(Pageable pageable);

    /**
     * Function: findAllById
     *
     * Parameters:
     *
     *    ids - Identifiers.
     *
     * Returns:
     *
     *    The accounts that exist among them (empty list if {@code ids} is empty).
     */
    List<UserAccount> findAllById(Collection<UUID> ids);

    /**
     * Function: search
     *
     * Search by name, username or email (case-insensitive) among the non-suspended accounts.
     *
     * Parameters:
     *
     *    query    - Text to search for; wildcards are treated as literal text.
     *    pageable - Page.
     *
     * Returns:
     *
     *    The matching accounts.
     */
    Page<UserAccount> search(String query, Pageable pageable);

    /**
     * Function: neverLoggedIn
     *
     * ACTIVE accounts that have never signed in, with optional search by name, username or email.
     *
     * Parameters:
     *
     *    query    - Text to search for.
     *    pageable - Page.
     *
     * Returns:
     *
     *    The matching accounts.
     */
    Page<UserAccount> neverLoggedIn(String query, Pageable pageable);

    /**
     * Function: searchIds
     *
     * Ids of the accounts whose name, username or email contain the text (max. {@code limit}).
     *
     * Parameters:
     *
     *    query - Text to search for.
     *    limit - Maximum results (at least 1).
     *
     * Returns:
     *
     *    The identifiers.
     */
    List<UUID> searchIds(String query, int limit);

    /**
     * Function: activeUserIds
     *
     * Returns:
     *
     *    Ids of all the ACTIVE accounts of the current tenant (audience of institutional notices).
     */
    List<UUID> activeUserIds();

    /**
     * Function: update
     *
     * Null fields = no change; a blank {@code nationalId} deletes it. Leaving SUSPENDED takes a plan seat again. If the
     * status changes it publishes {@link UserStatusChanged} after the commit.
     *
     * Parameters:
     *
     *    id          - Account.
     *    displayName - Display name.
     *    locale      - Language; it must be one of those enabled at the institution.
     *    timezone    - IANA zone; blank leaves it "unset" (UTC) and an explicit UTC is stored as {@code Etc/UTC}.
     *    status      - Status.
     *    nationalId  - National ID or document number (up to 30 characters).
     *
     * Returns:
     *
     *    The updated account.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND}, {@code VALIDATION} (field error) or {@code PLAN_LIMIT_REACHED}.
     */
    UserAccount update(UUID id, String displayName, String locale, String timezone, UserAccount.UserStatusView status, String nationalId);

    /**
     * Function: verifyPassword
     *
     * Checks the password and, if the stored hash is from an old algorithm, replaces it with an Argon2 one. It does not count the attempt
     * (that is what {@link #recordFailure} and {@link #recordSuccess} are for).
     *
     * Parameters:
     *
     *    userId      - Account.
     *    rawPassword - Password in the clear.
     *
     * Returns:
     *
     *    true if it matches; false if not, or if the account has no password.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if the account does not exist.
     */
    boolean verifyPassword(UUID userId, String rawPassword);

    /**
     * Function: changePassword
     *
     * Stores a password already prepared with {@link #preparePassword}; {@code NOT_FOUND} if the account does not exist.
     *
     * Parameters:
     *
     *    userId   - Account.
     *    password - Prepared password.
     */
    void changePassword(UUID userId, PreparedPassword password);

    /**
     * Function: recordFailure
     *
     * Counts a failed password attempt, in its own transaction; on reaching the threshold of the institution's lockout policy the
     * account is locked for a while.
     *
     * Parameters:
     *
     *    userId - Account.
     */
    void recordFailure(UUID userId);

    /**
     * Function: recordSuccess
     *
     * Records a successful password sign-in (clears the failure counter), in its own transaction.
     *
     * Parameters:
     *
     *    userId - Account.
     */
    void recordSuccess(UUID userId);
}
