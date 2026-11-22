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
 * Único punto para calcular y verificar hashes de contraseña. Escribe Argon2 con prefijo {@code {argon2}} y sigue aceptando
 * {@code {bcrypt}} y Argon2 en formato PHC al verificar (ver {@link #needsRehash(String)}).
 *
 * Dos defensas: (1) limita cuántos cálculos corren a la vez, porque cada Argon2 ocupa memoria y un núcleo; (2) antes de verificar rechaza
 * hashes cuyo coste declarado supere los topes ({@link #costWithinLimits(String)}), ya que el hash puede venir de un respaldo subido por
 * una institución. Quien lo use no debe tener una transacción abierta (la espera de turno retendría una conexión del pool).
 */
@Component
public class PasswordHasher {

    /** Topes de coste aceptados al verificar: los de Argon2 son los que escribe este codificador (un test falla si se desalinean). */
    static final int MIN_BCRYPT_COST = 4;
    static final int MAX_BCRYPT_COST = 12;
    static final int MAX_ARGON2_MEMORY_KIB = 16384;
    static final int MAX_ARGON2_ITERATIONS = 2;
    static final int MAX_ARGON2_PARALLELISM = 1;
    private static final int MIN_ARGON2_MEMORY_KIB = 8;
    private static final int MAX_HASH_LENGTH = 256;
    private static final int DEFAULT_MAX_CONCURRENT = 8;

    private static final Logger log = LoggerFactory.getLogger(PasswordHasher.class);

    // Anclados (se usan con matches()), solo ASCII y con cuantificadores acotados: sin retroceso catastrófico.
    private static final Pattern BCRYPT = Pattern.compile("\\{bcrypt\\}\\$2[aby]\\$([0-9]{2})\\$[./A-Za-z0-9]{53}");
    private static final Pattern ARGON2 = Pattern.compile("(?:\\{argon2\\})?\\$argon2(?:id|i|d)\\$v=19"
            + "\\$m=([0-9]{1,6}),t=([0-9]{1,2}),p=([0-9]{1,2})\\$[A-Za-z0-9+/]{11,86}\\$[A-Za-z0-9+/]{16,86}");

    private final PasswordEncoder encoder;
    private final Semaphore permits;
    private final int maxConcurrent;

    /** Con el tope por defecto (el de {@link #concurrencyFor} sin configurar). */
    public PasswordHasher() {
        this(new Semaphore(concurrencyFor(0, Runtime.getRuntime().availableProcessors())));
    }

    /** {@code configured}: {@code app.security.password-hash-concurrency}; 0 o menos = por defecto. */
    @Autowired
    public PasswordHasher(@Value("${app.security.password-hash-concurrency:0}") int configured) {
        this(new Semaphore(concurrencyFor(configured, Runtime.getRuntime().availableProcessors())));
        log.info("Hash de contraseñas (Argon2): hasta {} cálculos a la vez", maxConcurrent);
    }

    /**
     * Cuántos cálculos a la vez: lo configurado o, sin configurar, los núcleos que ve la JVM, nunca menos de 2 ni más de
     * {@value #DEFAULT_MAX_CONCURRENT}. El techo importa en un servidor grande y compartido: la JVM puede ver decenas de núcleos (48 en
     * producción) y un tope igual a todos ellos no frena nada.
     */
    static int concurrencyFor(int configured, int cores) {
        return configured > 0 ? configured : Math.min(DEFAULT_MAX_CONCURRENT, Math.max(2, cores));
    }

    /** El tope de cálculos a la vez con el que se creó. */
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
     *    raw - Contraseña en claro.
     *
     * Returns:
     *
     *    El hash Argon2 con prefijo {@code {argon2}}.
     */
    public String hash(String raw) { return limited(() -> encoder.encode(raw)); }

    /**
     * Function: matches
     *
     * Nunca ejecuta una KDF con parámetros fuera de los topes: el hash puede venir de un respaldo subido por la institución.
     *
     * Parameters:
     *
     *    raw  - Contraseña en claro.
     *    hash - Hash almacenado.
     *
     * Returns:
     *
     *    true si el hash está dentro de los topes de coste y coincide con la contraseña.
     */
    public boolean matches(String raw, String hash) { return costWithinLimits(hash) && limited(() -> encoder.matches(raw, hash)); }

    /**
     * Como mucho tantos cálculos a la vez como permisos ({@link #concurrencyFor}): cada Argon2 ocupa 16 MiB y un núcleo entero durante
     * decenas de milisegundos, y sin tope un aula que entra a la vez los lanza todos juntos (cientos de MiB de golpe y la CPU sin sitio
     * para el resto de peticiones). Quien no tiene permiso espera su turno; con hilos virtuales la espera no ocupa un hilo del sistema.
     * Por eso quien llama no debe tener una transacción abierta: esperaría turno con una conexión del pool tomada.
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
     * true solo si el hash tiene una de las formas que esta aplicación escribe o admite ({@code {bcrypt}} con coste acotado, o
     * Argon2 en formato PHC con o sin prefijo {@code {argon2}}) y sus parámetros de coste no superan los topes. El coste lo fija
     * el propio texto del hash, así que cualquier otra cosa (otro algoritmo, parámetros mayores, formato dudoso) se rechaza.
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
     *    hash - Hash almacenado.
     *
     * Returns:
     *
     *    true si el hash no usa el algoritmo por defecto (o es null) y conviene re-hashear tras un login correcto.
     */
    public boolean needsRehash(String hash) { return hash == null || !hash.startsWith("{argon2}"); }
}
