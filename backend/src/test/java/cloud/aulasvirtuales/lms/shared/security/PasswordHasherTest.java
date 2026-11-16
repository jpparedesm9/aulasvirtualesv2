package cloud.aulasvirtuales.lms.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class PasswordHasherTest {

    private static final String SALT = "c29tZXNhbHRzb21lc2FsdA";                              // 16 bytes
    private static final String HASH = "RdescudvJCsgt3ub+b+dWRWJTmaaJObG0000000000A";         // 32 bytes
    private static final String BCRYPT_TAIL = "N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private final PasswordHasher hasher = new PasswordHasher();

    private static String argon2(String params) { return "$argon2id$v=19$" + params + "$" + SALT + "$" + HASH; }

    // ---- tope de cálculos a la vez: cada Argon2 ocupa 16 MiB y un núcleo; un aula entrando a la vez no puede lanzarlos todos juntos

    @Test
    void aVerificationWaitsWhileEveryPermitIsTaken() throws Exception {
        Semaphore permits = new Semaphore(1);
        PasswordHasher limited = new PasswordHasher(permits);
        String hash = limited.hash("ClaveUser123");
        permits.acquire();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> pending = pool.submit(() -> limited.matches("ClaveUser123", hash));
            assertThatThrownBy(() -> pending.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            permits.release();
            assertThat(pending.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(permits.availablePermits()).isEqualTo(1);   // lo devuelve al terminar
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aNewHashWaitsWhileEveryPermitIsTaken() throws Exception {
        Semaphore permits = new Semaphore(0);
        PasswordHasher limited = new PasswordHasher(permits);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<String> pending = pool.submit(() -> limited.hash("ClaveUser123"));
            assertThatThrownBy(() -> pending.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            permits.release();
            assertThat(pending.get(10, TimeUnit.SECONDS)).startsWith("{argon2}");
            assertThat(permits.availablePermits()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    /** Lo que se rechaza por formato o por coste no calcula nada: no hace cola detrás de los cálculos de verdad. */
    @Test
    void aHashOutsideTheLimitsIsRejectedWithoutWaitingForAPermit() {
        PasswordHasher saturated = new PasswordHasher(new Semaphore(0));
        assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> assertThat(saturated.matches("x", argon2("m=4194304,t=2,p=1"))).isFalse());
    }

    // ---- cuántos a la vez: por defecto los núcleos, entre 2 y 8; el servidor de producción enseña 48 y sin techo el tope no frenaba nada

    @Test
    void byDefaultAsManyAtOnceAsCoresButBetweenTwoAndEight() {
        assertThat(PasswordHasher.concurrencyFor(0, 1)).isEqualTo(2);
        assertThat(PasswordHasher.concurrencyFor(0, 4)).isEqualTo(4);
        assertThat(PasswordHasher.concurrencyFor(0, 48)).isEqualTo(8);
    }

    @Test
    void aConfiguredLimitIsUsedAsIs() {
        assertThat(PasswordHasher.concurrencyFor(1, 48)).isEqualTo(1);
        assertThat(PasswordHasher.concurrencyFor(24, 4)).isEqualTo(24);
        assertThat(new PasswordHasher(3).maxConcurrent()).isEqualTo(3);
    }

    /** La propiedad llega al bean: con el nombre mal escrito se quedaría el valor por defecto sin avisar. */
    @Test
    void theLimitComesFromConfiguration() {
        new ApplicationContextRunner().withBean(PasswordHasher.class).withPropertyValues("app.security.password-hash-concurrency=3")
                .run(context -> assertThat(context.getBean(PasswordHasher.class).maxConcurrent()).isEqualTo(3));
    }

    @Test
    void ownHashesVerifyAndStayWithinLimits() {
        String hash = hasher.hash("ClaveUser123");
        assertThat(hash).startsWith("{argon2}");
        assertThat(PasswordHasher.costWithinLimits(hash)).isTrue();
        assertThat(PasswordHasher.costWithinLimits(hash.substring("{argon2}".length()))).isTrue();   // sin prefijo también cae en Argon2
        assertThat(hasher.matches("ClaveUser123", hash)).isTrue();
        assertThat(hasher.matches("otra", hash)).isFalse();

        String bcrypt = "{bcrypt}" + new BCryptPasswordEncoder().encode("ClaveUser123");
        assertThat(PasswordHasher.costWithinLimits(bcrypt)).isTrue();
        assertThat(hasher.matches("ClaveUser123", bcrypt)).isTrue();
        assertThat(hasher.matches("otra", bcrypt)).isFalse();
    }

    /** Si el codificador sube sus parámetros (o alguien baja los topes), los hashes propios dejarían de verificar: que falle aquí. */
    @Test
    void capsMatchTheParametersTheEncoderWrites() {
        Matcher m = Pattern.compile("\\$m=([0-9]+),t=([0-9]+),p=([0-9]+)\\$").matcher(hasher.hash("x"));
        assertThat(m.find()).isTrue();
        assertThat(Integer.parseInt(m.group(1))).isEqualTo(PasswordHasher.MAX_ARGON2_MEMORY_KIB);
        assertThat(Integer.parseInt(m.group(2))).isEqualTo(PasswordHasher.MAX_ARGON2_ITERATIONS);
        assertThat(Integer.parseInt(m.group(3))).isEqualTo(PasswordHasher.MAX_ARGON2_PARALLELISM);

        Matcher b = Pattern.compile("^\\$2[aby]\\$([0-9]{2})\\$").matcher(new BCryptPasswordEncoder().encode("x"));
        assertThat(b.find()).isTrue();
        assertThat(Integer.parseInt(b.group(1))).isBetween(PasswordHasher.MIN_BCRYPT_COST, PasswordHasher.MAX_BCRYPT_COST);
    }

    @Test
    void argon2ParametersAboveTheEncoderOnesAreRejected() {
        assertThat(PasswordHasher.costWithinLimits(argon2("m=16384,t=2,p=1"))).isTrue();
        assertThat(PasswordHasher.costWithinLimits("{argon2}" + argon2("m=16384,t=2,p=1"))).isTrue();
        assertThat(PasswordHasher.costWithinLimits(argon2("m=4096,t=1,p=1"))).isTrue();
        for (String params : new String[]{"m=16385,t=2,p=1", "m=4194304,t=2,p=1", "m=16384,t=3,p=1", "m=16384,t=99,p=1",
                "m=16384,t=2,p=2", "m=16384,t=0,p=1", "m=16384,t=2,p=0", "m=0,t=2,p=1", "m=9999999,t=2,p=1", "m=16384,t=100,p=1",
                "m=-1,t=2,p=1", "m=+16384,t=2,p=1", "m=16384, t=2,p=1", "t=2,m=16384,p=1", "m=16384,t=2", "m=16384,t=2,p=1,x=1",
                "m=１６３８４,t=2,p=1", "m=١٦,t=2,p=1"}) {
            assertThat(PasswordHasher.costWithinLimits(argon2(params))).as(params).isFalse();
            assertThat(PasswordHasher.costWithinLimits("{argon2}" + argon2(params))).as(params).isFalse();
        }
    }

    @Test
    void bcryptCostIsBounded() {
        assertThat(PasswordHasher.costWithinLimits("{bcrypt}$2a$04$" + BCRYPT_TAIL)).isTrue();
        assertThat(PasswordHasher.costWithinLimits("{bcrypt}$2b$12$" + BCRYPT_TAIL)).isTrue();
        assertThat(PasswordHasher.costWithinLimits("{bcrypt}$2y$10$" + BCRYPT_TAIL)).isTrue();
        for (String bad : new String[]{"{bcrypt}$2a$13$" + BCRYPT_TAIL, "{bcrypt}$2a$31$" + BCRYPT_TAIL, "{bcrypt}$2a$03$" + BCRYPT_TAIL,
                "{bcrypt}$2a$1$" + BCRYPT_TAIL, "{bcrypt}$2a$010$" + BCRYPT_TAIL, "{bcrypt}$2a$١٠$" + BCRYPT_TAIL,
                "$2a$10$" + BCRYPT_TAIL,                                        // sin prefijo iría al codificador por defecto
                "{bcrypt}$2a$10$" + BCRYPT_TAIL + "x", "{bcrypt}$2a$10$" + BCRYPT_TAIL + "\n", " {bcrypt}$2a$10$" + BCRYPT_TAIL,
                "{bcrypt}$2x$10$" + BCRYPT_TAIL}) {
            assertThat(PasswordHasher.costWithinLimits(bad)).as(bad).isFalse();
        }
    }

    @Test
    void anythingElseIsRejected() {
        for (String bad : new String[]{null, "", "x", "{noop}secreta", "{pbkdf2}abc", "{scrypt}$e0801$abc$def", "{argon2}", "{argon2}x",
                "{bcrypt}" + argon2("m=16384,t=2,p=1"), "{argon2}{argon2}" + argon2("m=16384,t=2,p=1"),
                "$argon2id$v=16$m=16384,t=2,p=1$" + SALT + "$" + HASH, "$argon2id$m=16384,t=2,p=1$" + SALT + "$" + HASH,
                "$argon2x$v=19$m=16384,t=2,p=1$" + SALT + "$" + HASH, "$argon2id$v=19$m=16384,t=2,p=1$" + SALT + "$",
                "$argon2id$v=19$m=16384,t=2,p=1$$" + HASH, argon2("m=16384,t=2,p=1") + "\n", argon2("m=16384,t=2,p=1") + "$x",
                "$argon2id$v=19$m=16384,t=2,p=1$" + SALT + "$" + "A".repeat(87), "$argon2id$v=19$m=16384,t=2,p=1$" + "A".repeat(87) + "$" + HASH,
                "{argon2}" + "A".repeat(100_000)}) {
            assertThat(PasswordHasher.costWithinLimits(bad)).as(String.valueOf(bad).length() > 80 ? "(largo)" : bad).isFalse();
        }
    }

    /** Un hash con coste desmedido no llega a la KDF: matches responde false al momento. */
    @Test
    void matchesNeverRunsAnOutOfBoundsKdf() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertThat(hasher.matches("x", "{bcrypt}$2a$31$" + BCRYPT_TAIL)).isFalse();
            assertThat(hasher.matches("x", "{argon2}" + argon2("m=999999,t=99,p=1"))).isFalse();
            assertThat(hasher.matches("x", argon2("m=999999,t=99,p=1"))).isFalse();
            assertThat(hasher.matches("x", null)).isFalse();
        });
    }
}
