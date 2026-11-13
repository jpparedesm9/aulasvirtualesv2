package cloud.aulasvirtuales.lms.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Las credenciales nunca imprimen el secreto: un {@code log.debug("{}", creds)} o un mensaje de excepción no lo filtra. */
class SsoProvidersCredentialsTest {

    @Test
    void toStringMasksTheClientSecret() {
        SsoProviders.Credentials creds = new SsoProviders.Credentials("client-123.apps.example", "very-secret-value-0001");

        assertThat(creds.toString()).doesNotContain("very-secret-value-0001").contains("clientId=client-123.apps.example")
                .contains("clientSecret=***");
        assertThat(creds.clientSecret()).isEqualTo("very-secret-value-0001");
    }

    @Test
    void aMissingSecretIsNotDisguisedAsSet() {
        assertThat(new SsoProviders.Credentials("id", null).toString()).contains("clientSecret=null");
    }
}
