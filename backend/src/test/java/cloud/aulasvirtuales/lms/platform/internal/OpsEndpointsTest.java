package cloud.aulasvirtuales.lms.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class OpsEndpointsTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;

    @Test
    void probesAndApiDocsAreReachableWithoutTenantOrToken() {
        assertThat(mvc.get().uri("/actuator/health/liveness").header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/health/readiness").header("Host", "10.0.0.1")).hasStatusOk();
        assertThat(mvc.get().uri("/v3/api-docs").header("Host", "aulasvirtuales.cloud")).hasStatusOk()
                .bodyJson().extractingPath("$.components.securitySchemes.bearerAuth.scheme").isEqualTo("bearer");
    }

    @Test
    void sensitiveActuatorEndpointsAreNotExposed() {
        assertThat(mvc.get().uri("/actuator/env").header("Host", "10.0.0.1").exchange().getResponse().getStatus()).isIn(401, 404);
        assertThat(mvc.get().uri("/actuator/beans").header("Host", "10.0.0.1").exchange().getResponse().getStatus()).isIn(401, 404);
    }
}
