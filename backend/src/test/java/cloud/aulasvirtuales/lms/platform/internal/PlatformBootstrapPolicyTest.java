package cloud.aulasvirtuales.lms.platform.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import cloud.aulasvirtuales.lms.shared.security.PasswordPolicy;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

class PlatformBootstrapPolicyTest {

    private final PlatformUserRepository repo = mock(PlatformUserRepository.class);

    private PlatformAccountService service() {
        ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        ms.setDefaultLocale(Locale.forLanguageTag("es"));
        return new PlatformAccountService(repo, new PasswordHasher(), new PasswordPolicy(new Messages(ms)),
                mock(PlatformLoginThrottle.class));
    }

    @Test
    void weakBootstrapPasswordFailsStartupWithClearMessage() {
        when(repo.count()).thenReturn(0L);
        assertThatThrownBy(() -> service().ensureBootstrapAdmin("root@example.com", "debil"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bootstrap-admin-password");
        verify(repo, never()).save(any());
    }

    @Test
    void compliantBootstrapPasswordCreatesAdminOnce() {
        when(repo.count()).thenReturn(0L);
        assertThatCode(() -> service().ensureBootstrapAdmin("root@example.com", "Segura12345")).doesNotThrowAnyException();
        verify(repo).save(any(PlatformUser.class));
    }

    @Test
    void blankConfigurationIsNoOp() {
        service().ensureBootstrapAdmin("", "Segura12345");
        service().ensureBootstrapAdmin("root@example.com", " ");
        verify(repo, never()).save(any());
    }
}
