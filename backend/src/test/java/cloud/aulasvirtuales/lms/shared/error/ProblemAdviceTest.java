package cloud.aulasvirtuales.lms.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

class ProblemAdviceTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;

    @Test
    void domainExceptionBecomesLocalizedProblem() {
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", "en"))
                .hasStatus(409)
                .hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson()
                .extractingPath("$.code").isEqualTo("SLUG_TAKEN");
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", "en"))
                .bodyJson().extractingPath("$.detail").isEqualTo("The subdomain demo is already in use.");
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", "es"))
                .bodyJson().extractingPath("$.detail").isEqualTo("El subdominio demo ya está en uso.");
    }

    @Test
    void beanValidationBecomes422WithFieldErrors() {
        assertThat(mvc.post().uri("/api/public/probe/validate")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", "es")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\"}"))
                .hasStatus(422)
                .bodyJson()
                .extractingPath("$.errors[0].field").isEqualTo("name");
    }
}
