package cloud.aulasvirtuales.lms.platform.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Class: PlatformLoginThrottle
 *
 * Throttle for the platform login, in the database (shared across replicas and persistent across restarts).
 * <ul>
 *   <li>Attempts from addresses not recognized for the account share one window per subject: past the threshold they are
 *       rejected without evaluating the password until the window ends. Rejected ones neither write nor extend it.</li>
 *   <li>An address becomes recognized only with a successful login from it. While it is, it does not depend on that window (whoever
 *       knows the email cannot lock out the administrator), but it carries its own counter of consecutive failures: on reaching
 *       the threshold it stops being recognized.</li>
 * </ul>
 * Each attempt is counted with a single atomic statement BEFORE computing the hash, so parallel requests do not exceed the
 * threshold. Direct JDBC in autocommit: no connection or row lock is held while Argon2 runs. The time is the
 * database's. An unknown email executes the same statements as an existing one (with an id that does not exist).
 */
@Component
public class PlatformLoginThrottle {

    public enum Path { DISABLED, RECOGNISED, SHARED }

    /**
     * Class: Admission
     *
     * Through which path the attempt was admitted and what number it makes in its counter (0 with the throttle disabled).
     */
    public record Admission(Path path, int count) { }

    private static final Logger log = LoggerFactory.getLogger(PlatformLoginThrottle.class);
    private static final UUID NO_ACCOUNT = new UUID(0L, 0L);
    private static final String NO_ADDRESS = "-";   // never stored: an unreadable address never becomes recognized
    private static final int PRUNE_BATCH = 200;
    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");
    private static final Pattern IPV6_CHARS = Pattern.compile("[0-9a-fA-F:][0-9a-fA-F:.]{1,44}");

    private final JdbcClient jdbc;
    private final PlatformLoginThrottleProperties props;

    public PlatformLoginThrottle(DataSource dataSource, PlatformLoginThrottleProperties props) {
        this.jdbc = JdbcClient.create(dataSource);
        this.props = props;
    }

    /**
     * Function: subject
     *
     * Subject key: SHA-256 (hex, 64 characters) of the normalized login; the submitted text is never stored or logged.
     */
    public static String subject(String login) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(login.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Function: clientKey
     *
     * Address key: the full IPv4, or the /64 of an IPv6. Null if it is not a literal address (it never resolves names).
     */
    public static String clientKey(String address) {
        if (address == null) return null;
        String a = address.trim();
        if (a.startsWith("[") && a.endsWith("]")) a = a.substring(1, a.length() - 1);
        int zone = a.indexOf('%');
        if (zone >= 0) a = a.substring(0, zone);
        Matcher v4 = IPV4.matcher(a);
        if (v4.matches()) {
            StringBuilder sb = new StringBuilder("4:");
            for (int i = 1; i <= 4; i++) {
                int octet = Integer.parseInt(v4.group(i));
                if (octet > 255) return null;
                if (i > 1) sb.append('.');
                sb.append(octet);
            }
            return sb.toString();
        }
        if (a.indexOf(':') < 0 || !IPV6_CHARS.matcher(a).matches()) return null;
        try {
            InetAddress parsed = InetAddress.getByName(a);   // with ':' and only literal characters there is no DNS lookup
            if (parsed instanceof Inet4Address) return "4:" + parsed.getHostAddress();   // ::ffff:a.b.c.d
            if (parsed instanceof Inet6Address) return "6:" + HexFormat.of().formatHex(parsed.getAddress(), 0, 8);
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Function: admit
     *
     * Counts the attempt and decides whether the password is evaluated. Throws {@code RATE_LIMITED} (with {@code retryAfterSeconds}) if the
     * subject's shared window is closed and the address is not recognized.
     *
     * Parameters:
     *
     *    userId - Active account the login corresponds to, or null if it does not exist.
     */
    public Admission admit(UUID userId, String subject, String clientKey) {
        if (!props.enabled()) return new Admission(Path.DISABLED, 0);
        Optional<Integer> pending = jdbc.sql("""
                UPDATE platform_login_address SET failures = failures + 1
                WHERE platform_user_id = :user AND client_key = :key
                  AND last_success_at > now() - (:remember * interval '1 second') AND failures < :threshold
                RETURNING failures""")
                .param("user", userId != null ? userId : NO_ACCOUNT)
                .param("key", clientKey != null ? clientKey : NO_ADDRESS)
                .param("remember", props.remember().toSeconds())
                .param("threshold", props.threshold())
                .query(Integer.class).optional();
        if (pending.isPresent()) return new Admission(Path.RECOGNISED, pending.get());

        // Fixed window per subject: it restarts if it already expired; if it is full nothing is updated (and RETURNING returns no row).
        Optional<Integer> attempts = jdbc.sql("""
                INSERT INTO platform_login_attempt AS a (subject, window_start, attempts) VALUES (:subject, now(), 1)
                ON CONFLICT (subject) DO UPDATE SET
                  attempts = CASE WHEN a.window_start <= now() - (:window * interval '1 second') THEN 1 ELSE a.attempts + 1 END,
                  window_start = CASE WHEN a.window_start <= now() - (:window * interval '1 second') THEN now() ELSE a.window_start END
                WHERE a.window_start <= now() - (:window * interval '1 second') OR a.attempts < :threshold
                RETURNING attempts""")
                .param("subject", subject)
                .param("window", props.window().toSeconds())
                .param("threshold", props.threshold())
                .query(Integer.class).optional();
        if (attempts.isEmpty()) {
            throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", retryAfter(subject));
        }
        if (attempts.get() == 1) pruneAttempts();
        return new Admission(Path.SHARED, attempts.get());
    }

    /**
     * Function: failed
     *
     * Wrong password: the attempt is already counted. It leaves only one warning per lockout (the failure that exhausts the counter), with
     * identifiers and never with the submitted text; attempts rejected afterwards log nothing.
     */
    public void failed(UUID userId, String subject, Admission admission) {
        if (admission.count() != props.threshold()) return;
        if (admission.path() == Path.RECOGNISED) {
            log.warn("Platform login: address no longer recognised after {} consecutive failures, account={}", admission.count(), userId);
        } else if (admission.path() == Path.SHARED) {
            log.warn("Platform login: attempt window closed (up to {}s) for unrecognised addresses, subject={} account={}",
                    props.window().toSeconds(), subject.substring(0, 12), userId != null ? userId : "-");
        }
    }

    /**
     * Function: succeeded
     *
     * Successful login: the address becomes recognized (and its counter goes to zero); if it came in through the shared window, it is released.
     */
    public void succeeded(UUID userId, String subject, String clientKey, Admission admission) {
        if (admission.path() == Path.DISABLED) return;
        if (admission.path() == Path.SHARED) {
            jdbc.sql("DELETE FROM platform_login_attempt WHERE subject = :subject").param("subject", subject).update();
        }
        if (clientKey == null) return;
        jdbc.sql("""
                INSERT INTO platform_login_address (platform_user_id, client_key, last_success_at, failures)
                VALUES (:user, :key, now(), 0)
                ON CONFLICT (platform_user_id, client_key) DO UPDATE SET last_success_at = now(), failures = 0""")
                .param("user", userId).param("key", clientKey).update();
        pruneAddresses();
    }

    private long retryAfter(String subject) {
        long window = props.window().toSeconds();
        long left = jdbc.sql("""
                SELECT ceil(extract(epoch FROM (window_start + (:window * interval '1 second') - now())))::bigint
                FROM platform_login_attempt WHERE subject = :subject""")
                .param("window", window).param("subject", subject)
                .query(Long.class).optional().orElse(1L);
        return Math.max(1L, Math.min(window, left));
    }

    // Opportunistic, bounded cleanup; if it fails it does not prevent the login (the expired rows do not affect the result).
    private void pruneAttempts() {
        try {
            jdbc.sql("""
                    DELETE FROM platform_login_attempt WHERE subject IN (
                      SELECT subject FROM platform_login_attempt
                      WHERE window_start <= now() - (:window * interval '1 second')
                      ORDER BY window_start LIMIT :batch FOR UPDATE SKIP LOCKED)""")
                    .param("window", props.window().toSeconds()).param("batch", PRUNE_BATCH).update();
        } catch (DataAccessException e) {
            log.debug("Platform login: attempt pruning skipped: {}", e.getMessage());
        }
    }

    private void pruneAddresses() {
        try {
            jdbc.sql("""
                    DELETE FROM platform_login_address WHERE (platform_user_id, client_key) IN (
                      SELECT platform_user_id, client_key FROM platform_login_address
                      WHERE last_success_at <= now() - (:remember * interval '1 second')
                      ORDER BY last_success_at LIMIT :batch FOR UPDATE SKIP LOCKED)""")
                    .param("remember", props.remember().toSeconds()).param("batch", PRUNE_BATCH).update();
        } catch (DataAccessException e) {
            log.debug("Platform login: address pruning skipped: {}", e.getMessage());
        }
    }
}
