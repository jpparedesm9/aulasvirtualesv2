package cloud.aulasvirtuales.lms.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import com.jayway.jsonpath.JsonPath;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.ProblemDetail;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;

class ProblemAdviceWriteTest {

    private static ProblemAdvice advice() {
        ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        return new ProblemAdvice(new Messages(ms));
    }

    @Test
    void writesValidJsonWithTypedProperties() throws Exception {
        String detail = "q\" b\\ nl\n tab\t ctl\u0001 ñ";
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
        pd.setTitle("Conflict");
        pd.setProperty("code", "SLUG_TAKEN");
        pd.setProperty("count", 3);
        pd.setProperty("ok", true);
        Map<String, String> err = new LinkedHashMap<>();
        err.put("field", "name");
        err.put("message", "bad \"x\"");
        pd.setProperty("errors", List.of(err));
        pd.setProperty("nothing", null);

        MockHttpServletResponse response = new MockHttpServletResponse();
        advice().write(response, pd);

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getCharacterEncoding()).isEqualTo("UTF-8");
        String body = response.getContentAsString();
        assertThat(JsonPath.<String>read(body, "$.detail")).isEqualTo(detail);
        assertThat(JsonPath.<Integer>read(body, "$.status")).isEqualTo(409);
        assertThat(JsonPath.<String>read(body, "$.code")).isEqualTo("SLUG_TAKEN");
        assertThat(JsonPath.<Integer>read(body, "$.count")).isEqualTo(3);
        assertThat(JsonPath.<Boolean>read(body, "$.ok")).isTrue();
        assertThat(JsonPath.<String>read(body, "$.errors[0].field")).isEqualTo("name");
        assertThat(JsonPath.<String>read(body, "$.errors[0].message")).isEqualTo("bad \"x\"");
        assertThat(JsonPath.<Object>read(body, "$.nothing")).isNull();
    }
}
