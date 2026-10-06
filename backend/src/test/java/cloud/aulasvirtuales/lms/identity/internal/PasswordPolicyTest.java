package cloud.aulasvirtuales.lms.identity.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

class PasswordPolicyTest {

    @BeforeEach void spanish() { LocaleContextHolder.setLocale(Locale.forLanguageTag("es")); }
    @AfterEach void reset() { LocaleContextHolder.resetLocaleContext(); }

    private PasswordPolicy policy() {
        ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        ms.setDefaultLocale(Locale.forLanguageTag("es"));
        return new PasswordPolicy(new Messages(ms));
    }

    @Test
    void acceptsCompliantPassword() {
        assertThatCode(() -> policy().validate("Segura123", new PasswordPolicy.PolicyRules(8, true, true, false)))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAndListsEveryBrokenRule() {
        assertThatThrownBy(() -> policy().validate("corta", new PasswordPolicy.PolicyRules(8, true, true, true)))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    Object[] args = ((DomainException) ex).args();
                    org.assertj.core.api.Assertions.assertThat(String.valueOf(args[0]))
                            .contains("8").contains("dígito").contains("mayúscula").contains("símbolo");
                });
    }
}
