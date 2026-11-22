package cloud.aulasvirtuales.lms.shared.security;

import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Class: PasswordHasher
 *
 * Single point to compute and verify password hashes. Writes Argon2 with the {@code {argon2}} prefix and still accepts
 * {@code {bcrypt}} and Argon2 in PHC format when verifying (see {@link #needsRehash(String)}).
 *
 * Two defenses: (1) it limits how many computations run at once, because each Argon2 takes memory and a core; (2) before verifying it rejects
 * hashes whose declared cost exceeds the caps ({@link #costWithinLimits(String)}), since the hash may come from a backup uploaded by
 * an institution. Whoever uses it must not have an open transaction (waiting for a turn would hold a pool connection).
 */
@Component
public class PasswordHasher {

    /** Cost caps accepted when verifying: the Argon2 ones are what this encoder writes (a test fails if they get misaligned). */
    static final int MIN_BCRYPT_COST = 4;
    static final int MAX_BCRYPT_COST = 12;
    static final int MAX_ARGON2_MEMORY_KIB = 16384;
    static final int MAX_ARGON2_ITERATIONS = 2;
    static final int MAX_ARGON2_PARALLELISM = 1;
    private static final int MIN_ARGON2_MEMORY_KIB = 8;
    private static final int MAX_HASH_LENGTH = 256;
    private static final int DEFAULT_MAX_CONCURRENT = 8;

    private static final Logger log = LoggerFactory.getLogger(PasswordHasher.class);

    // Anchored (used with matches()), ASCII only and with bounded quantifiers: no catastrophic backtracking.
    private static final Pattern BCRYPT = Pattern.compile("\\{bcrypt\\}\\$2[aby]\\$([0-9]{2})\\$[./A-Za-z0-9]{53}");
    private static final Pattern ARGON2 = Pattern.compile("(?:\\{argon2\\})?\\$argon2(?:id|i|d)\\$v=19"
            + "\\$m=([0-9]{1,6}),t=([0-9]{1,2}),p=([0-9]{1,2})\\$[A-Za-z0-9+/]{11,86}\\$[A-Za-z0-9+/]{16,86}");

    private final PasswordEncoder encoder;
    private final Semaphore permits;
    private final int maxConcurrent;

    /** With the default cap (the one of {@link #concurrencyFor} when unconfigured). */
    public PasswordHasher() {
        this(new Semaphore(concurrencyFor(0, Runtime.getRuntime().availableProcessors())));
    }

    /** {@code configured}: {@code app.security.password-hash-concurrency}; 0 or less = default. */
    @Autowired
    public PasswordHasher(@Value("${app.security.password-hash-concurrency:0}") int configured) {
        this(new Semaphore(concurrencyFor(configured, Runtime.getRuntime().availableProcessors())));
        log.info("Hash de contraseñas (Argon2): hasta {} cálculos a la vez", maxConcurrent);
    }

    /**
     * How many computations at once: the configured value or, when unconfigured, the cores the JVM sees, never fewer than 2 or more than
     * {@value #DEFAULT_MAX_CONCURRENT}. The ceiling matters on a large shared server: the JVM may see dozens of cores (48 in
     * production) and a cap equal to all of them restrains nothing.
     */
    static int concurrencyFor(int configured, int cores) {
        return configured > 0 ? configured : Math.min(DEFAULT_MAX_CONCURRENT, Math.max(2, cores));
    }

    /** The cap on simultaneous computations it was created with. */
    public int maxConcurrent() { return maxConcurrent; }

    PasswordHasher(Semaphore permits) {
        this.permits = permits;
        this.maxConcurrent = permits.availablePermits();
        Argon2PasswordEncoder argon2 = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
        DelegatingPasswordEncoder delegating = new DelegatingPasswordEncoder("argon2",
                Map.of("argon2", argon2, "bcrypt", new BCryptPasswordEncoder()));
        delegating.setDefaultPasswordEncoderForMatches(argon2);
        this.encoder = delegating;
    }

    /**
     * Function: hash
     *
     * Parameters:
     *
     *    raw - Password in the clear.
     *
     * Returns:
     *
     *    The Argon2 hash with the {@code {argon2}} prefix.
     */
    public String hash(String raw) { return limited(() -> encoder.encode(raw)); }

    /**
     * Function: matches
     *
     * It never runs a KDF with parameters outside the caps: the hash may come from a backup uploaded by the institution.
     *
     * Parameters:
     *
     *    raw  - Password in the clear.
     *    hash - Stored hash.
     *
     * Returns:
     *
     *    true if the hash is within the cost caps and matches the password.
     */
    public boolean matches(String raw, String hash) { return costWithinLimits(hash) && limited(() -> encoder.matches(raw, hash)); }

    /**
     * At most as many simultaneous computations as permits ({@link #concurrencyFor}): each Argon2 takes 16 MiB and an entire core for
     * tens of milliseconds, and without a cap a classroom signing in at once launches them all together (hundreds of MiB at once and the CPU with no room
     * for the rest of the requests). Whoever has no permit waits their turn; with virtual threads the wait does not occupy a system thread.
     * That is why the caller must not have an open transaction: it would wait for a turn holding a pool connection.
     */
    private <T> T limited(Supplier<T> kdf) {
        permits.acquireUninterruptibly();
        try {
            return kdf.get();
        } finally {
            permits.release();
        }
    }

    /**
     * Function: costWithinLimits
     *
     * true only if the hash has one of the shapes this application writes or admits ({@code {bcrypt}} with bounded cost, or
     * Argon2 in PHC format with or without the {@code {argon2}} prefix) and its cost parameters do not exceed the caps. The cost is set by
     * the hash text itself, so anything else (another algorithm, larger parameters, a dubious format) is rejected.
     */
    public static boolean costWithinLimits(String hash) {
        if (hash == null || hash.length() > MAX_HASH_LENGTH) return false;
        Matcher bcrypt = BCRYPT.matcher(hash);
        if (bcrypt.matches()) {
            int cost = Integer.parseInt(bcrypt.group(1));
            return cost >= MIN_BCRYPT_COST && cost <= MAX_BCRYPT_COST;
        }
        Matcher argon2 = ARGON2.matcher(hash);
        if (!argon2.matches()) return false;
        int m = Integer.parseInt(argon2.group(1)), t = Integer.parseInt(argon2.group(2)), p = Integer.parseInt(argon2.group(3));
        return m >= MIN_ARGON2_MEMORY_KIB && m <= MAX_ARGON2_MEMORY_KIB && t >= 1 && t <= MAX_ARGON2_ITERATIONS
                && p >= 1 && p <= MAX_ARGON2_PARALLELISM;
    }

    /**
     * Function: needsRehash
     *
     * Parameters:
     *
     *    hash - Stored hash.
     *
     * Returns:
     *
     *    true if the hash does not use the default algorithm (or is null) and it is worth rehashing after a successful login.
     */
    public boolean needsRehash(String hash) { return hash == null || !hash.startsWith("{argon2}"); }
}
