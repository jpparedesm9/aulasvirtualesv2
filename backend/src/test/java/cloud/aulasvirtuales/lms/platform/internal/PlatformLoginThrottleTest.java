package cloud.aulasvirtuales.lms.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import cloud.aulasvirtuales.lms.shared.security.PasswordPolicy;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformLoginThrottleTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Clave12345";
    private static final String HOME = "203.0.113.10";

    @Autowired PlatformUserRepository users;
    @Autowired PasswordPolicy policy;
    @Autowired DataSource dataSource;
    @Autowired JdbcClient jdbc;
    @Autowired MockMvcTester mvc;

    /** Cuenta las contraseñas que de verdad se evalúan (cada una es un Argon2). */
    static class CountingHasher extends PasswordHasher {
        final AtomicInteger evaluations = new AtomicInteger();

        @Override
        public boolean matches(String raw, String hash) {
            evaluations.incrementAndGet();
            return super.matches(raw, hash);
        }
    }

    private final CountingHasher hasher = new CountingHasher();
    private final AtomicInteger nextAddress = new AtomicInteger(1);

    private PlatformAccountService service(int threshold) {
        var props = new PlatformLoginThrottleProperties(threshold, Duration.ofMinutes(30), Duration.ofDays(90));
        return new PlatformAccountService(users, hasher, policy, new PlatformLoginThrottle(dataSource, props));
    }

    private String email() { return "pt" + System.nanoTime() + "@example.com"; }

    private PlatformUser account(String email) {
        return users.saveAndFlush(new PlatformUser(email, new PasswordHasher().hash(PASSWORD)));
    }

    /** Una dirección distinta cada vez, nunca usada por la cuenta. */
    private String stranger() { return "198.51.100." + nextAddress.getAndIncrement(); }

    private static void assertRateLimited(DomainException e) {
        assertThat(e).isNotNull();
        assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
        assertThat((Long) e.properties().get("retryAfterSeconds")).isBetween(1L, 1800L);
    }

    private DomainException refused(PlatformAccountService s, String email, String password, String address) {
        return catchThrowableOfType(DomainException.class, () -> s.authenticate(email, password, address));
    }

    @Test
    void thresholdClosesUnrecognisedAddressesEvenForTheCorrectPassword() {
        PlatformAccountService s = service(5);
        String email = email();
        account(email);
        for (int i = 0; i < 5; i++) assertThat(s.authenticate(email, "mala" + i, stranger())).isEmpty();
        assertThat(hasher.evaluations).hasValue(5);
        OffsetDateTime windowStart = windowStart(email);

        assertRateLimited(refused(s, email, PASSWORD, stranger()));
        assertRateLimited(refused(s, email.toUpperCase(), "otra", stranger()));

        assertThat(hasher.evaluations).as("los rechazados no evalúan la contraseña").hasValue(5);
        assertThat(windowStart(email)).as("los rechazados no alargan la ventana").isEqualTo(windowStart);
    }

    @Test
    void windowReopensWhenItEnds() {
        PlatformAccountService s = service(5);
        String email = email();
        account(email);
        for (int i = 0; i < 5; i++) s.authenticate(email, "mala", stranger());
        assertRateLimited(refused(s, email, PASSWORD, stranger()));

        jdbc.sql("update platform_login_attempt set window_start = now() - interval '31 minutes' where subject = :s")
                .param("s", PlatformLoginThrottle.subject(email)).update();

        assertThat(s.authenticate(email, PASSWORD, stranger())).isPresent();
    }

    @Test
    void recognisedAddressStillLogsInWhileTheSharedWindowIsClosed() {
        PlatformAccountService s = service(5);
        String email = email();
        account(email);
        assertThat(s.authenticate(email, PASSWORD, HOME)).isPresent();
        assertThat(s.authenticate(email, PASSWORD, "2001:db8:1:2::10")).isPresent();

        for (int i = 0; i < 5; i++) assertThat(s.authenticate(email, "mala", stranger())).isEmpty();
        assertRateLimited(refused(s, email, PASSWORD, stranger()));

        assertThat(s.authenticate(email, PASSWORD, HOME)).isPresent();
        assertThat(s.authenticate(email, PASSWORD, "2001:db8:1:2:ffff::1")).as("mismo /64").isPresent();
        assertRateLimited(refused(s, email, PASSWORD, "2001:db8:1:3::10"));
        // el éxito desde una dirección reconocida no reabre la ventana para las demás
        assertRateLimited(refused(s, email, PASSWORD, stranger()));
    }

    @Test
    void recognitionExpiresAfterTheRememberPeriod() {
        PlatformAccountService s = service(5);
        String email = email();
        PlatformUser u = account(email);
        assertThat(s.authenticate(email, PASSWORD, HOME)).isPresent();
        for (int i = 0; i < 5; i++) s.authenticate(email, "mala", stranger());
        jdbc.sql("update platform_login_address set last_success_at = now() - interval '91 days' where platform_user_id = :u")
                .param("u", u.getId()).update();

        assertRateLimited(refused(s, email, PASSWORD, HOME));
    }

    @Test
    void parallelWrongGuessesEvaluateAtMostThresholdPasswords() throws Exception {
        PlatformAccountService s = service(5);
        String email = email();
        account(email);
        int n = 20;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            for (int i = 0; i < n; i++) {
                String address = stranger();
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        s.authenticate(email, "mala", address);
                        return false;
                    } catch (DomainException e) {
                        return e.code() == ErrorCode.RATE_LIMITED;
                    }
                }));
            }
            start.countDown();
            int refused = 0;
            for (Future<Boolean> f : results) if (f.get()) refused++;
            assertThat(refused).isEqualTo(n - 5);
        }
        assertThat(hasher.evaluations).hasValue(5);
    }

    @Test
    void parallelWrongGuessesFromARecognisedAddressAreBoundedToo() throws Exception {
        PlatformAccountService s = service(5);
        String email = email();
        account(email);
        assertThat(s.authenticate(email, PASSWORD, HOME)).isPresent();
        hasher.evaluations.set(0);
        int n = 20;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            for (int i = 0; i < n; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try { s.authenticate(email, "mala", HOME); } catch (DomainException ignored) { }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : results) f.get();
        }
        // 5 como dirección reconocida y, al dejar de serlo, 5 por la ventana compartida
        assertThat(hasher.evaluations).hasValue(10);
    }

    @Test
    void consecutiveFailuresFromARecognisedAddressUnrecogniseIt() {
        PlatformAccountService s = service(5);
        String email = email();
        PlatformUser u = account(email);
        assertThat(s.authenticate(email, PASSWORD, HOME)).isPresent();
        for (int i = 0; i < 5; i++) s.authenticate(email, "mala", stranger());   // ventana compartida cerrada

        for (int i = 0; i < 5; i++) assertThat(s.authenticate(email, "mala" + i, HOME)).isEmpty();

        assertThat(failures(u, "4:" + HOME)).isEqualTo(5);
        assertRateLimited(refused(s, email, PASSWORD, HOME));
    }

    @Test
    void failuresFromARecognisedAddressAreConsecutiveASuccessClearsThem() {
        PlatformAccountService s = service(5);
        String email = email();
        PlatformUser u = account(email);
        assertThat(s.authenticate(email, PASSWORD, HOME)).isPresent();
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 4; i++) assertThat(s.authenticate(email, "mala", HOME)).isEmpty();
            assertThat(s.authenticate(email, PASSWORD, HOME)).isPresent();
            assertThat(failures(u, "4:" + HOME)).isZero();
        }
        assertThat(attempts(email)).as("la dirección reconocida no gasta la ventana compartida").isNull();
    }

    @Test
    void unknownAndInactiveEmailsAreThrottledIdentically() {
        PlatformAccountService s = service(5);
        String unknown = email();
        String inactive = email();
        PlatformUser u = account(inactive);
        jdbc.sql("update platform_user set active = false where id = :id").param("id", u.getId()).update();

        for (String email : List.of(unknown, inactive)) {
            hasher.evaluations.set(0);
            for (int i = 0; i < 5; i++) assertThat(s.authenticate(email, PASSWORD, stranger())).isEmpty();
            assertThat(hasher.evaluations).as("hash de relleno: mismo trabajo que una cuenta real").hasValue(5);
            assertRateLimited(refused(s, " " + email.toUpperCase() + " ", PASSWORD, stranger()));
            assertThat(hasher.evaluations).hasValue(5);
            assertThat(attempts(email)).isEqualTo(5);
        }
        assertThat(jdbc.sql("select count(*) from platform_login_address where platform_user_id = :u").param("u", u.getId())
                .query(Long.class).single()).isZero();
    }

    @Test
    void successResetsTheSharedWindowAndRecognisesTheAddress() {
        PlatformAccountService s = service(5);
        String email = email();
        PlatformUser u = account(email);
        for (int i = 0; i < 4; i++) assertThat(s.authenticate(email, "mala", stranger())).isEmpty();

        assertThat(s.authenticate(email, PASSWORD, HOME)).isPresent();   // quinto intento de la ventana

        assertThat(attempts(email)).isNull();
        assertThat(failures(u, "4:" + HOME)).isZero();
        for (int i = 0; i < 5; i++) assertThat(s.authenticate(email, "mala", stranger())).isEmpty();
        assertRateLimited(refused(s, email, PASSWORD, stranger()));
    }

    @Test
    void thresholdZeroDisablesTheThrottle() {
        PlatformAccountService s = service(0);
        String email = email();
        PlatformUser u = account(email);
        for (int i = 0; i < 12; i++) assertThat(s.authenticate(email, "mala", stranger())).isEmpty();
        assertThat(s.authenticate(email, PASSWORD, stranger())).isPresent();
        assertThat(hasher.evaluations).hasValue(13);
        assertThat(attempts(email)).isNull();
        assertThat(jdbc.sql("select count(*) from platform_login_address where platform_user_id = :u").param("u", u.getId())
                .query(Long.class).single()).isZero();
    }

    @Test
    void expiredRowsArePrunedOnWrite() {
        PlatformAccountService s = service(5);
        String stale = PlatformLoginThrottle.subject(email());
        jdbc.sql("insert into platform_login_attempt(subject, window_start, attempts) values (:s, now() - interval '2 hours', 3)")
                .param("s", stale).update();
        PlatformUser gone = account(email());
        jdbc.sql("insert into platform_login_address(platform_user_id, client_key, last_success_at) values (:u, '4:192.0.2.1', now() - interval '100 days')")
                .param("u", gone.getId()).update();

        String email = email();
        account(email);
        assertThat(s.authenticate(email, PASSWORD, HOME)).isPresent();

        assertThat(jdbc.sql("select count(*) from platform_login_attempt where subject = :s").param("s", stale).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from platform_login_address where platform_user_id = :u").param("u", gone.getId())
                .query(Long.class).single()).isZero();
    }

    @Test
    void clientKeyIsTheFullIpv4OrTheIpv6Slash64() {
        assertThat(PlatformLoginThrottle.clientKey("203.0.113.10")).isEqualTo("4:203.0.113.10");
        assertThat(PlatformLoginThrottle.clientKey(" 203.000.113.010 ")).isEqualTo("4:203.0.113.10");
        assertThat(PlatformLoginThrottle.clientKey("::ffff:203.0.113.10")).isEqualTo("4:203.0.113.10");
        assertThat(PlatformLoginThrottle.clientKey("2001:db8:1:2::10")).isEqualTo("6:20010db800010002");
        assertThat(PlatformLoginThrottle.clientKey("[2001:DB8:1:2:aaaa:bbbb:cccc:dddd]")).isEqualTo("6:20010db800010002");
        assertThat(PlatformLoginThrottle.clientKey("fe80::1%eth0")).isEqualTo("6:fe80000000000000");
        assertThat(PlatformLoginThrottle.clientKey("::1")).isEqualTo("6:0000000000000000");
        for (String bad : new String[] {null, "", "spoofed", "example.com", "256.1.1.1", "1.2.3", "dead:beef", "a:b:c:d:e:f:g:h", "x".repeat(300)}) {
            assertThat(PlatformLoginThrottle.clientKey(bad)).as(String.valueOf(bad)).isNull();
        }
    }

    @Test
    void unparseableAddressIsNeverRecognised() {
        PlatformAccountService s = service(5);
        String email = email();
        PlatformUser u = account(email);
        assertThat(s.authenticate(email, PASSWORD, "spoofed")).isPresent();
        assertThat(jdbc.sql("select count(*) from platform_login_address where platform_user_id = :u").param("u", u.getId())
                .query(Long.class).single()).isZero();
    }

    @Test
    void propertiesRejectValuesOutOfBounds() {
        Duration window = Duration.ofMinutes(30);
        Duration remember = Duration.ofDays(90);
        assertThatThrownBy(() -> new PlatformLoginThrottleProperties(-1, window, remember)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlatformLoginThrottleProperties(101, window, remember)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlatformLoginThrottleProperties(5, Duration.ZERO, remember)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlatformLoginThrottleProperties(5, Duration.ofDays(2), remember)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlatformLoginThrottleProperties(5, window, Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlatformLoginThrottleProperties(5, window, Duration.ofDays(4000))).isInstanceOf(IllegalArgumentException.class);
        assertThat(new PlatformLoginThrottleProperties(0, window, remember).enabled()).isFalse();
    }

    // --- HTTP: el contexto usa los valores por defecto (5 intentos / 30 min) y la IP llega por X-Forwarded-For (un salto de confianza) ---

    private MvcTestResult login(String email, String password, String address) {
        return mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").header("X-Forwarded-For", address)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(email, password)).exchange();
    }

    @Test
    void closedWindowAnswers429WithRetryAfterForKnownAndUnknownLoginsAlike() {
        String known = email();
        account(known);
        assertThat(login(known, PASSWORD, HOME)).hasStatusOk();
        for (String email : List.of(known, email())) {
            for (int i = 0; i < 5; i++) assertThat(login(email, "mala", stranger())).hasStatus(401);
            MvcTestResult closed = login(email, PASSWORD, stranger());
            assertThat(closed).hasStatus(429).bodyJson().extractingPath("$.code").isEqualTo("RATE_LIMITED");
            assertThat(Long.parseLong(closed.getResponse().getHeader("Retry-After"))).isBetween(1L, 1800L);
        }
        assertThat(login(known, PASSWORD, HOME)).as("la dirección reconocida entra con la ventana cerrada").hasStatusOk();
    }

    private Integer attempts(String email) {
        return jdbc.sql("select attempts from platform_login_attempt where subject = :s")
                .param("s", PlatformLoginThrottle.subject(email)).query(Integer.class).optional().orElse(null);
    }

    private OffsetDateTime windowStart(String email) {
        return jdbc.sql("select window_start from platform_login_attempt where subject = :s")
                .param("s", PlatformLoginThrottle.subject(email)).query(OffsetDateTime.class).single();
    }

    private int failures(PlatformUser u, String clientKey) {
        return jdbc.sql("select failures from platform_login_address where platform_user_id = :u and client_key = :k")
                .param("u", u.getId()).param("k", clientKey).query(Integer.class).single();
    }
}
