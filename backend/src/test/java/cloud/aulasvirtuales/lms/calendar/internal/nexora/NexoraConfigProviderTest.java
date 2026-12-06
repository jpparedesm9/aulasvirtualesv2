package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Wiring of the Nexora settings in the Spring context: the test fake is the default base URL and, without a key, Nexora is not configured. */
class NexoraConfigProviderTest extends AbstractIntegrationTest {

    @Autowired NexoraConfigProvider provider;
    @Autowired NexoraProperties props;

    @Test
    void emptyBaseUrlSettingFallsBackToTheConfiguredDefault() {
        assertThat(props.defaultBaseUrl()).isEqualTo(FakeNexora.get().baseUrl());
        assertThat(provider.current().baseUrl()).isEqualTo(FakeNexora.get().baseUrl());
    }

    @Test
    void withoutKeyItIsNotConfiguredAndRequireFails() {
        assertThat(provider.current().isConfigured()).isFalse();
        assertThatThrownBy(provider::require)
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.MEETINGS_NOT_CONFIGURED));
    }
}
