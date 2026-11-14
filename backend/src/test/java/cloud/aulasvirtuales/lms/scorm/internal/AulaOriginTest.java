package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** El origen del aula que va firmado en el token: {@code https} salvo en local; un host raro es 422. */
class AulaOriginTest {

    @Test
    void httpsByDefault() {
        assertThat(AulaOrigin.of("acme.aulasvirtuales.cloud")).isEqualTo("https://acme.aulasvirtuales.cloud");
        assertThat(AulaOrigin.of("Campus.Ejemplo.EDU")).as("en minúsculas, como el origen del navegador").isEqualTo("https://campus.ejemplo.edu");
        assertThat(AulaOrigin.of("campus.ejemplo.edu:8443")).isEqualTo("https://campus.ejemplo.edu:8443");
        assertThat(AulaOrigin.of("campus.ejemplo.edu:443")).as("sin el puerto por defecto").isEqualTo("https://campus.ejemplo.edu");
        assertThat(AulaOrigin.of("localhost.evil.com")).isEqualTo("https://localhost.evil.com");
    }

    @Test
    void httpForLocalhost() {
        assertThat(AulaOrigin.of("localhost:3000")).isEqualTo("http://localhost:3000");
        assertThat(AulaOrigin.of("acme.localhost:3000")).isEqualTo("http://acme.localhost:3000");
        assertThat(AulaOrigin.of("localhost")).isEqualTo("http://localhost");
        assertThat(AulaOrigin.of("acme.localhost:80")).isEqualTo("http://acme.localhost");
        assertThat(AulaOrigin.of("127.0.0.1:3000")).isEqualTo("http://127.0.0.1:3000");
        assertThat(AulaOrigin.of("127.0.0.1")).isEqualTo("http://127.0.0.1");
        assertThat(AulaOrigin.of("127.0.0.10")).as("solo esa dirección").isEqualTo("https://127.0.0.10");
    }

    /** El BFF reenvía el host sin puerto: en desarrollo el aula local toma el puerto configurado ({@code app.scorm.aula-port}). */
    @Test
    void localHostWithoutPortTakesTheConfiguredAulaPort() {
        assertThat(AulaOrigin.of("acme.localhost", 3000)).isEqualTo("http://acme.localhost:3000");
        assertThat(AulaOrigin.of("localhost", 3000)).isEqualTo("http://localhost:3000");
        assertThat(AulaOrigin.of("127.0.0.1", 3000)).isEqualTo("http://127.0.0.1:3000");
        assertThat(AulaOrigin.of("acme.localhost:3001", 3000)).as("un puerto explícito manda").isEqualTo("http://acme.localhost:3001");
        assertThat(AulaOrigin.of("acme.localhost", 80)).as("sin el puerto por defecto").isEqualTo("http://acme.localhost");
        assertThat(AulaOrigin.of("acme.aulasvirtuales.cloud", 3000)).as("un host público nunca lo toma").isEqualTo("https://acme.aulasvirtuales.cloud");
        assertThat(AulaOrigin.of("acme.localhost", null)).isEqualTo("http://acme.localhost");
    }

    @Test
    void oddHostIs422() {
        for (String bad : List.of("acme.cloud/evil", "acme\".cloud", "acme.cloud:", "acme.cloud:123456", "acme.cloud:0", "acme.cloud:99999",
                "", "acme cloud", "acme.cloud\r\nX: y", "user@acme.cloud", "[::1]:3000")) {
            DomainException e = catchThrowableOfType(DomainException.class, () -> AulaOrigin.of(bad));
            assertThat(e).as(bad).isNotNull();
            assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
            assertThat(e.properties().get("errors")).isEqualTo(List.of(Map.of("field", "origin", "reason", "invalid")));
        }
        assertThat(catchThrowableOfType(DomainException.class, () -> AulaOrigin.of(null))).isNotNull();
    }
}
