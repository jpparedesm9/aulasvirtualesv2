package cloud.aulasvirtuales.lms.auth.internal.sso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.auth.internal.sso.TenantSignInConfig.Signup;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SignInDomainsTest {

    @Test
    void normalizesCaseSpacesAndDuplicates() {
        assertThat(SignInDomains.normalize(List.of(" Colegio.EDU.ec ", "colegio.edu.ec", "", "Otro.org"))).containsExactly("colegio.edu.ec", "otro.org");
        assertThat(SignInDomains.normalize(null)).isEmpty();
    }

    @Test
    void acceptsPlainDomains() {
        assertThatCode(() -> SignInDomains.validate(Signup.DOMAINS, List.of("colegio.edu.ec", "alumnos.colegio.edu.ec"))).doesNotThrowAnyException();
        assertThatCode(() -> SignInDomains.validate(Signup.ANYONE, List.of())).doesNotThrowAnyException();
        assertThatCode(() -> SignInDomains.validate(Signup.NONE, List.of())).doesNotThrowAnyException();
    }

    @Test
    void rejectsWildcardsPublicMailAndMalformedDomains() {
        for (String bad : List.of("*.colegio.edu.ec", "gmail.com", "hotmail.com", "googlemail.com", "outlook.com", "live.com", "msn.com",
                "yahoo.com", "icloud.com", "proton.me", "protonmail.com", "no_dominio", "con espacio.com", "-a.com", "a..com")) {
            assertThatThrownBy(() -> SignInDomains.validate(Signup.DOMAINS, List.of(bad))).as(bad)
                    .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
        }
    }

    @Test
    void reportsTheReasonPerDomain() {
        assertThatThrownBy(() -> SignInDomains.validate(Signup.DOMAINS, List.of("ok.edu.ec", "gmail.com", "*.x.com")))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.properties().get("errors").toString())
                        .contains("domain=gmail.com, reason=public_mail").contains("domain=*.x.com, reason=wildcard").doesNotContain("ok.edu.ec"));
    }

    @Test
    void domainsModeNeedsAtLeastOneAndNeverMoreThanTwenty() {
        assertThatThrownBy(() -> SignInDomains.validate(Signup.DOMAINS, List.of())).isInstanceOf(DomainException.class);
        List<String> twenty = IntStream.rangeClosed(1, 20).mapToObj(i -> "d" + i + ".edu.ec").toList();
        assertThatCode(() -> SignInDomains.validate(Signup.DOMAINS, twenty)).doesNotThrowAnyException();
        List<String> twentyOne = IntStream.rangeClosed(1, 21).mapToObj(i -> "d" + i + ".edu.ec").toList();
        assertThatThrownBy(() -> SignInDomains.validate(Signup.DOMAINS, twentyOne))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
    }

    @Test
    void domainOfTakesWhatFollowsTheLastAt() {
        assertThat(SignInDomains.domainOf("Ana@Alumnos.Colegio.edu.ec")).isEqualTo("alumnos.colegio.edu.ec");
        assertThat(SignInDomains.domainOf("\"a@b\"@Colegio.edu.ec")).isEqualTo("colegio.edu.ec");
        assertThat(SignInDomains.domainOf("sin-arroba")).isEmpty();
        assertThat(SignInDomains.domainOf(null)).isEmpty();
    }
}
