package cloud.aulasvirtuales.lms.tenancy.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Contexto Spring propio (propiedad distinta): comprueba la protección opcional X-Internal-Token del endpoint "ask". */
@TestPropertySource(properties = "app.internal-token=secret")
class TlsAllowTokenTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;

    @Test
    void missingOrWrongTokenIsForbidden() {
        assertThat(mvc.get().uri("/internal/tls/allow?domain=x.aulasvirtuales.cloud").header("Host", "10.0.0.1")).hasStatus(403);
        assertThat(mvc.get().uri("/internal/tls/allow?domain=x.aulasvirtuales.cloud").header("Host", "10.0.0.1")
                .header("X-Internal-Token", "nope")).hasStatus(403);
    }

    @Test
    void correctTokenIsAccepted() {
        assertThat(mvc.get().uri("/internal/tls/allow?domain=x.aulasvirtuales.cloud").header("Host", "10.0.0.1")
                .header("X-Internal-Token", "secret")).hasStatusOk();
        assertThat(mvc.get().uri("/internal/tls/allow?domain=evil.example.com").header("Host", "10.0.0.1")
                .header("X-Internal-Token", "secret")).hasStatus(403);
    }
}
