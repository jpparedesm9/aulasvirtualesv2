package cloud.aulasvirtuales.lms.tenancy.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import java.util.List;
import org.junit.jupiter.api.Test;

class SlugPolicyTest {

    private final SlugPolicy policy = new SlugPolicy(new TenancyProperties(
            "aulasvirtuales.cloud", List.of("aulasvirtuales.cloud"), List.of("www", "api", "admin", "media")));

    @Test
    void acceptsValidSlugAndBuildsHostname() {
        policy.validate("colegio-san-jose");
        assertThat(policy.hostnameFor("colegio-san-jose")).isEqualTo("colegio-san-jose.aulasvirtuales.cloud");
    }

    @Test
    void rejectsShortUppercaseReservedAndEdgeHyphens() {
        for (String bad : List.of("ab", "Colegio", "-abc", "abc-", "a_b", "www", "api", "media", "a".repeat(64))) {
            assertThatThrownBy(() -> policy.validate(bad))
                    .as(bad)
                    .isInstanceOf(DomainException.class);
        }
    }
}
