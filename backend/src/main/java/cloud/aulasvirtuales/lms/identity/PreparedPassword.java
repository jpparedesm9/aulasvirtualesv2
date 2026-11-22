package cloud.aulasvirtuales.lms.identity;

/**
 * Interface: PreparedPassword
 *
 * A password that has already passed the institution's policy and whose hash is already computed. Only
 * {@link UserAccounts#preparePassword} creates it and only {@link UserAccounts} knows how to read it: whoever carries it from one place to another sees nothing of it.
 *
 * It exists to separate the hash computation (Argon2, expensive on purpose) from the transaction that stores it: it is prepared with no open
 * transaction and handed over afterwards, already inside, to {@link UserAccounts#create(NewUser, PreparedPassword)},
 * {@link UserAccounts#createPending(NewUser, PreparedPassword)} or {@link UserAccounts#changePassword}.
 */
public interface PreparedPassword { }
