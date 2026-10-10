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
    void domainPropertiesTravelInTheProblem() {
        var r = mvc.get().uri("/api/public/probe/quota").header("Host", "aulasvirtuales.cloud").header("Accept-Language", "es");
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(mvc.get().uri("/api/public/probe/quota").header("Host", "aulasvirtuales.cloud"))
                .bodyJson().extractingPath("$.availableBytes").isEqualTo(1024);
        assertThat(mvc.get().uri("/api/public/probe/quota").header("Host", "aulasvirtuales.cloud"))
                .bodyJson().extractingPath("$.limitBytes").isEqualTo(4096);
    }

    @Test
    void retryAfterPropertyAlsoTravelsAsHeader() {
        var busy = mvc.get().uri("/api/public/probe/busy").header("Host", "aulasvirtuales.cloud");
        assertThat(busy).hasStatus(503).hasHeader("Retry-After", "5").hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson().extractingPath("$.retryAfterSeconds").isEqualTo(5);
        assertThat(mvc.get().uri("/api/public/probe/conflict").header("Host", "aulasvirtuales.cloud")).hasStatus(409)
                .headers().doesNotContainHeader("Retry-After");
    }

    @Test
    void quotaMessageSubstitutesArgumentInBothLanguages() {
        assertThat(mvc.get().uri("/api/public/probe/quota").header("Host", "aulasvirtuales.cloud").header("Accept-Language", "en"))
                .bodyJson().extractingPath("$.detail")
                .asString().contains("1,024").doesNotContain("{0}");
        assertThat(mvc.get().uri("/api/public/probe/quota").header("Host", "aulasvirtuales.cloud").header("Accept-Language", "es"))
                .bodyJson().extractingPath("$.detail")
                .asString().contains("1.024").doesNotContain("{0}");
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

    @Test
    void conflictProblemHasStableShape() {
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", "en"))
                .hasStatus(409)
                .bodyJson()
                .extractingPath("$.type").isEqualTo("https://aulasvirtuales.cloud/problems/slug-taken");
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud"))
                .bodyJson().extractingPath("$.title").isEqualTo("Conflict");
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud"))
                .bodyJson().extractingPath("$.status").isEqualTo(409);
    }

    @Test
    void defaultsToSpanishWithoutAcceptLanguage() {
        assertThat(mvc.get().uri("/api/public/probe/conflict")
                .header("Host", "aulasvirtuales.cloud"))
                .hasStatus(409)
                .bodyJson().extractingPath("$.detail").isEqualTo("El subdominio demo ya está en uso.");
    }

    @Test
    void fieldErrorMessagesAreLocalized() {
        assertThat(validate("es")).bodyJson()
                .extractingPath("$.errors[0].message").isEqualTo("Este campo es obligatorio.");
        assertThat(validate("en")).bodyJson()
                .extractingPath("$.errors[0].message").isEqualTo("This field is required.");
    }

    @Test
    void malformedJsonIsConformantProblem() {
        var result = mvc.post().uri("/api/public/probe/validate")
                .header("Host", "aulasvirtuales.cloud")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{");
        assertThat(result).hasStatus(400).bodyJson().extractingPath("$.code").isEqualTo("HTTP_400");
        assertThat(result).bodyJson().extractingPath("$.type").asString().endsWith("/problems/http-400");
        assertThat(result).bodyJson().extractingPath("$.detail").asString().isNotBlank();
    }

    @Test
    void mediaErrorsHaveStableCodesAndStatuses() {
        assertThat(mvc.get().uri("/api/public/probe/media?kind=config").header("Host", "aulasvirtuales.cloud"))
                .hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_NOT_CONFIGURED");
        assertThat(mvc.get().uri("/api/public/probe/media?kind=ready").header("Host", "aulasvirtuales.cloud"))
                .hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_NOT_READY");
        var provider = mvc.get().uri("/api/public/probe/media?kind=provider").header("Host", "aulasvirtuales.cloud").header("Accept-Language", "es");
        assertThat(provider).hasStatus(502).bodyJson().extractingPath("$.code").isEqualTo("MEDIA_PROVIDER_ERROR");
        assertThat(mvc.get().uri("/api/public/probe/media?kind=provider").header("Host", "aulasvirtuales.cloud").header("Accept-Language", "es"))
                .bodyJson().extractingPath("$.detail").asString().contains("503");
    }

    @Test
    void unhandledExceptionBecomesInternalError() {
        assertThat(mvc.get().uri("/api/public/probe/boom").header("Host", "aulasvirtuales.cloud"))
                .hasStatus(500)
                .bodyJson().extractingPath("$.code").isEqualTo("INTERNAL_ERROR");
    }

    private org.springframework.test.web.servlet.assertj.MvcTestResult validate(String lang) {
        return mvc.post().uri("/api/public/probe/validate")
                .header("Host", "aulasvirtuales.cloud")
                .header("Accept-Language", lang)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\"}")
                .exchange();
    }
}
