package cloud.aulasvirtuales.lms.scorm.internal;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Contenido SCORM ({@code app.scorm.*}).
 *
 * <ul>
 *   <li>{@code contentBaseUrl} ({@code SCORM_CONTENT_BASE_URL}): base del Worker de contenido, p. ej.
 *       {@code https://aulas-contenido.kiwikoders.com}; admite una ruta (en {@code dev}, {@code http://localhost:8080/api/dev/scorm}).
 *       {@code http} solo para {@code localhost}, {@code 127.0.0.1} y {@code *.localhost}.</li>
 *   <li>{@code signingKey} ({@code SCORM_SIGNING_KEY}): la clave HMAC del token, la misma que el secreto del Worker. Sin base y clave
 *       el contenido SCORM no está disponible ({@link #available()}).</li>
 *   <li>{@code tokenTtl} ({@code SCORM_TOKEN_TTL}): vigencia del token del contenido (6 h).</li>
 *   <li>{@code processDelay}: cada cuánto el trabajo de fondo busca paquetes por procesar (5 s); {@code sweepDelay}: cada cuánto se
 *       barren los paquetes sin uso (6 h); {@code sweepMinAge}: cuánto espera un paquete reemplazado (o fallido) antes de barrerse
 *       (24 h). Las primeras pasadas ({@code initial-delay}, {@code sweep-initial-delay}) las lee solo el programador.</li>
 *   <li>{@code workDir}: carpeta del {@code .zip} temporal mientras se procesa (el temporal del sistema por omisión); hace falta espacio
 *       del tamaño del {@code .zip} por réplica.</li>
 *   <li>{@code aulaPort} ({@code SCORM_AULA_PORT}): puerto del aula para los hosts locales ({@code localhost}, {@code *.localhost},
 *       {@code 127.0.0.1}) que llegan sin puerto, para el origen firmado ({@link AulaOrigin#of(String, Integer)}). Solo en {@code dev}
 *       ({@code 3000}); en producción, vacío.</li>
 * </ul>
 */
@ConfigurationProperties("app.scorm")
public record ScormProperties(String contentBaseUrl, String signingKey, Duration tokenTtl, Duration processDelay, Duration sweepDelay,
                              Duration sweepMinAge, Path workDir, Integer aulaPort) {

    public ScormProperties {
        if (aulaPort != null && (aulaPort < 1 || aulaPort > 65_535)) throw new IllegalArgumentException("app.scorm.aula-port debe estar entre 1 y 65535");
        contentBaseUrl = contentBaseUrl == null ? "" : stripTrailingSlash(contentBaseUrl.strip());
        signingKey = signingKey == null ? "" : signingKey;
        tokenTtl = tokenTtl == null ? Duration.ofHours(6) : tokenTtl;
        processDelay = processDelay == null ? Duration.ofSeconds(5) : processDelay;
        sweepDelay = sweepDelay == null ? Duration.ofHours(6) : sweepDelay;
        sweepMinAge = sweepMinAge == null ? Duration.ofHours(24) : sweepMinAge;
        workDir = workDir == null ? Path.of(System.getProperty("java.io.tmpdir")) : workDir;
        if (!contentBaseUrl.isEmpty()) validate(contentBaseUrl);
    }

    /** ¿Hay base del contenido y clave de firma? */
    public boolean available() {
        return !contentBaseUrl.isEmpty() && !signingKey.isBlank();
    }

    /** El origen de la base ({@code esquema://host[:puerto]}), sin la ruta; vacío si no hay base. */
    public String contentOrigin() {
        if (contentBaseUrl.isEmpty()) return "";
        URI uri = URI.create(contentBaseUrl);
        return uri.getScheme() + "://" + uri.getRawAuthority();
    }

    private static String stripTrailingSlash(String url) {
        String out = url;
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }

    /** {@code https://host[:puerto][/ruta]} sin query, fragmento ni credenciales; {@code http} solo en local. */
    private static void validate(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("app.scorm.content-base-url no es una URL válida");
        }
        String host = uri.getHost();
        boolean local = "http".equals(uri.getScheme()) && host != null
                && (host.equals("localhost") || host.equals("127.0.0.1") || host.endsWith(".localhost"));
        if (host == null || (!"https".equals(uri.getScheme()) && !local)) {
            throw new IllegalArgumentException("app.scorm.content-base-url debe ser https://host (http solo en localhost)");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("app.scorm.content-base-url no admite query, fragmento ni credenciales");
        }
    }

    @Override
    public String toString() {
        return "ScormProperties[contentBaseUrl=" + contentBaseUrl + ", signingKey=" + (signingKey.isBlank() ? "" : "****") + ", tokenTtl="
                + tokenTtl + ", processDelay=" + processDelay + ", sweepDelay=" + sweepDelay + ", sweepMinAge=" + sweepMinAge + ", workDir="
                + workDir + ", aulaPort=" + aulaPort + "]";
    }
}
